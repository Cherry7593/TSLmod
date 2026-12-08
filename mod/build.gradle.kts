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

val offline = gradle.startParameter.isOffline

fun resolveUpstreamJar(
    jarName: String,
    jarDirProp: String,
    repoProp: String,
    defaultRepoName: String,
    cacheDirName: String,
    releaseUrl: String,
): Provider<File> {
    val repoPath = "mod/versions/$mc/build/libs/$jarName"
    val jarDir = providers.gradleProperty(jarDirProp).orNull?.let(rootProject::file)
    val localCandidates = listOfNotNull(
        jarDir?.resolve(jarName), jarDir?.resolve(repoPath),
        providers.gradleProperty(repoProp).orNull?.let { rootProject.file(it).resolve(repoPath) },
        rootProject.file("../$defaultRepoName/$repoPath"), rootProject.file("../../$defaultRepoName/$repoPath"),
    )
    val cacheFile = rootProject.layout.buildDirectory.file("$cacheDirName/$jarName")
    return providers.provider {
        localCandidates.firstOrNull { it.isFile }?.let { return@provider it }
        val cached = cacheFile.get().asFile
        if (cached.isFile) return@provider cached

        val hint = "可用 -P$jarDirProp=<成品目录> 或 -P$repoProp=<仓库目录> 指定本地成品。"
        if (offline) throw GradleException("离线模式下未找到 $jarName。$hint")
        try {
            val dir = Files.createDirectories(cached.parentFile.toPath())
            val tmp = Files.createTempFile(dir, jarName, ".part")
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
            throw GradleException("无法从 $releaseUrl 下载或缓存 $jarName。$hint", e)
        }
        cached
    }
}

val yuiroadVersion = providers.gradleProperty("yuiroadVersion").get()
val yuiroadJarName = "yuiroad-fabric-$yuiroadVersion+mc$mc.jar"
val yuiroadJar = resolveUpstreamJar(
    jarName = yuiroadJarName,
    jarDirProp = "yuiroadJarDir",
    repoProp = "yuiroadRepo",
    defaultRepoName = "YuiRoad",
    cacheDirName = "yuiroad-cache",
    releaseUrl = "https://github.com/Cherry7593/YuiRoad/releases/download/v$yuiroadVersion/$yuiroadJarName",
)

val yuimorphVersion = providers.gradleProperty("yuimorphVersion").get()
val yuimorphJarName = "yuimorph-fabric-$yuimorphVersion+$mc.jar"
val yuimorphJar = resolveUpstreamJar(
    jarName = yuimorphJarName,
    jarDirProp = "yuimorphJarDir",
    repoProp = "yuimorphRepo",
    defaultRepoName = "YuiMorph",
    cacheDirName = "yuimorph-cache",
    releaseUrl = "https://github.com/Cherry7593/YuiMorph/releases/download/v$yuimorphVersion/$yuimorphJarName",
)

// Loom 1.19.1 拒绝 include(files(...))：文件依赖没有模块坐标。
// 给原件声明独立的 Gradle 变体；仅 include 解析它，不放入编译路径。
val roadArtifact = configurations.consumable("yuiroadClient") {
    outgoing.capability("moe.yui.road:yuiroad-fabric:$yuiroadVersion+mc$mc")
    outgoing.artifact(yuiroadJar)
}
val morphArtifact = configurations.consumable("yuimorphClient") {
    outgoing.capability("moe.yui.morph:yuimorph-fabric:$yuimorphVersion+$mc")
    outgoing.artifact(yuimorphJar)
}

dependencies {
    minecraft("com.mojang:minecraft:$mc")
    loomx.applyMojangMappings()
    modImplementation(libs.fabric.loader)
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApi")
    modImplementation(libs.fabric.kotlin)
    include(project(path = project.path, configuration = roadArtifact.name))
    include(project(path = project.path, configuration = morphArtifact.name))
    testImplementation(platform(libs.junit.bom))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    workingDir(temporaryDir) // Fabric 的测试日志只写入 build/。
}

tasks.withType<ProcessResources>().configureEach {
    val props = mapOf("version" to project.version.toString(), "mc" to mc, "target" to target,
        "loader" to libs.versions.fabric.loader.get(), "fabricKotlin" to libs.versions.fabric.kotlin.get())
    inputs.properties(props)
    filesMatching("fabric.mod.json") { expand(props) }
}
