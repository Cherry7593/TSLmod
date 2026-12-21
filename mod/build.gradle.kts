import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.ZipFile

plugins {
    kotlin("jvm")
    id("dev.kikugie.loom-back-compat")
}

val mc = sc.current.version
val (_, javaTarget, fabricApi) = rootProject.file("gradle/minecraft-targets.tsv").readLines()
    .map { it.split('\t') }.single { it.first() == mc }
val target = javaTarget.toInt()
kotlin.jvmToolchain(25)
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget("$target"))
tasks.withType<JavaCompile>().configureEach { options.release = target }

base.archivesName = "TSLmod"
version = "${rootProject.version}+mc$mc"
tasks.withType<org.gradle.api.tasks.bundling.AbstractArchiveTask>().configureEach {
    archiveVersion.set("${rootProject.version}-$mc")
}
loom {
    uncompressNestedJars.set(false)
    splitEnvironmentSourceSets()
    mods.register("tslmod") {
        sourceSet(sourceSets.main.get())
        sourceSet(sourceSets["client"])
    }
}

kotlin.target.compilations.named("test") { associateWith(kotlin.target.compilations["client"]) }

data class BundledMod(
    val id: String,
    val repo: String,
    val version: String,
    val group: String,
    val artifact: String,
    val mcPrefix: String,
    val mcStrategy: String,
    val jarLayout: String,
) {
    val repoName: String get() = repo.substringAfter('/')
    val targetMc: String
        get() = when (mcStrategy) {
            "universal" -> ""
            "minor" -> {
                val parts = mc.split('.')
                if (parts.size >= 3 && parts[0].toIntOrNull()?.let { it >= 26 } == true) {
                    "${parts[0]}.${parts[1]}"
                } else {
                    mc
                }
            }
            else -> mc
        }
    val artifactVersion: String
        get() = if (mcStrategy == "universal") version else "$version+${mcPrefix}$targetMc"
    val jarName: String
        get() = when (jarLayout) {
            "mc_version" -> "$artifact-${mcPrefix}$targetMc-$version.jar"
            else -> "$artifact-$artifactVersion.jar"
        }
}

val bundledMods = rootProject.file("gradle/bundled-mods.tsv").readLines()
    .filter { it.isNotBlank() && !it.startsWith("#") }
    .map { line ->
        val cols = line.split('\t')
        require(cols.size >= 7) { "gradle/bundled-mods.tsv 格式有误：$line" }
        val mcStrategy = cols.getOrNull(8)?.takeIf { it.isNotBlank() } ?: "exact"
        val jarLayout = cols.getOrNull(11)?.takeIf { it.isNotBlank() } ?: "version_mc"
        require(jarLayout == "version_mc" || jarLayout == "mc_version") { "未知 jar_layout：$jarLayout ($line)" }
        BundledMod(cols[0], cols[1], cols[2], cols[3], cols[4], cols[5], mcStrategy, jarLayout)
    }

val offline = gradle.startParameter.isOffline
val sharedBundledJarDir = providers.gradleProperty("bundledJarDir").orNull?.let(rootProject::file)

fun resolveUpstreamJar(mod: BundledMod): Provider<File> {
    val jarDirProp = "${mod.id}JarDir"
    val repoProp = "${mod.id}Repo"
    val repoPath = "mod/versions/$mc/build/libs/${mod.jarName}"
    val jarDir = providers.gradleProperty(jarDirProp).orNull?.let(rootProject::file)
    val localCandidates = listOfNotNull(
        jarDir?.resolve(mod.jarName), jarDir?.resolve(repoPath),
        sharedBundledJarDir?.resolve(mod.jarName),
        providers.gradleProperty(repoProp).orNull?.let { rootProject.file(it).resolve(repoPath) },
        rootProject.file("../${mod.repoName}/$repoPath"), rootProject.file("../../${mod.repoName}/$repoPath"),
    )
    val cacheFile = rootProject.layout.buildDirectory.file("${mod.id}-cache/${mod.jarName}")
    val releaseUrl = "https://github.com/${mod.repo}/releases/download/v${mod.version}/${mod.jarName}"
    return providers.provider {
        localCandidates.firstOrNull { it.isFile }?.let { return@provider it }
        val cached = cacheFile.get().asFile
        if (cached.isFile) return@provider cached

        val hint = "可用 -PbundledJarDir=<目录>、-P$jarDirProp=<成品目录> 或 -P$repoProp=<仓库目录> 指定本地成品。"
        if (offline) throw GradleException("离线模式下未找到 ${mod.jarName}。$hint")
        try {
            val dir = Files.createDirectories(cached.parentFile.toPath())
            val tmp = Files.createTempFile(dir, mod.jarName, ".part")
            try {
                val connection = URI(releaseUrl).toURL().openConnection().apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                }
                connection.getInputStream().use { input -> Files.newOutputStream(tmp).use(input::copyTo) }
                ZipFile(tmp.toFile()).use { requireNotNull(it.getEntry("fabric.mod.json")) }
                Files.move(tmp, cached.toPath(), ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(tmp)
            }
        } catch (e: Exception) {
            throw GradleException("无法从 $releaseUrl 下载或缓存 ${mod.jarName}。$hint", e)
        }
        cached
    }
}

// Loom 1.19.1 拒绝 include(files(...))：文件依赖没有模块坐标。
// 为清单中的每个上游原件声明独立 Gradle 变体；仅 include 解析它，不放入编译路径。
val bundledArtifacts = bundledMods.map { mod ->
    configurations.consumable("${mod.id}Client") {
        outgoing.capability("${mod.group}:${mod.artifact}:${mod.artifactVersion}")
        outgoing.artifact(resolveUpstreamJar(mod))
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$mc")
    loomx.applyMojangMappings()
    modImplementation(libs.fabric.loader)
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApi")
    modImplementation(libs.fabric.kotlin)
    bundledArtifacts.forEach { artifact ->
        include(project(path = project.path, configuration = artifact.name))
    }
    testImplementation(platform(libs.junit.bom))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    systemProperty("junit.jupiter.execution.timeout.default", "60 s")
    systemProperty("junit.jupiter.execution.timeout.thread.mode.default", "separate_thread")
    // 测配置读写不需要启动 Minecraft 的滚动日志；各测试 JVM 单独输出到 stderr。
    systemProperty("log4j.provider", "org.apache.logging.log4j.simple.internal.SimpleProvider")
    systemProperty("org.apache.logging.log4j.simplelog.level", "warn")
    workingDir(temporaryDir)
}

tasks.withType<ProcessResources>().configureEach {
    val props = mapOf("version" to project.version.toString(), "mc" to mc, "target" to target,
        "loader" to libs.versions.fabric.loader.get(), "fabricKotlin" to libs.versions.fabric.kotlin.get())
    inputs.properties(props)
    filesMatching("fabric.mod.json") { expand(props) }
}
