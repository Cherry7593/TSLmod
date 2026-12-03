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

val yuiroadVersion = providers.gradleProperty("yuiroadVersion").get()
val jarName = "yuiroad-fabric-$yuiroadVersion+mc$mc.jar"
val repoPath = "mod/versions/$mc/build/libs/$jarName"
val jarDir = providers.gradleProperty("yuiroadJarDir").orNull?.let(rootProject::file)
val localCandidates = listOfNotNull(
    jarDir?.resolve(jarName), jarDir?.resolve(repoPath),
    providers.gradleProperty("yuiroadRepo").orNull?.let { rootProject.file(it).resolve(repoPath) },
    rootProject.file("../YuiRoad/$repoPath"), rootProject.file("../../YuiRoad/$repoPath"),
)
val cacheFile = rootProject.layout.buildDirectory.file("yuiroad-cache/$jarName")
val offline = gradle.startParameter.isOffline
val yuiroadJar = providers.provider {
    localCandidates.firstOrNull { it.isFile }?.let { return@provider it }
    val cached = cacheFile.get().asFile
    if (cached.isFile) return@provider cached

    val url = "https://github.com/Cherry7593/YuiRoad/releases/download/v$yuiroadVersion/$jarName"
    val hint = "可用 -PyuiroadJarDir=<成品目录> 或 -PyuiroadRepo=<仓库目录> 指定本地成品。"
    if (offline) throw GradleException("离线模式下未找到 $jarName。$hint")
    try {
        val dir = Files.createDirectories(cached.parentFile.toPath())
        val tmp = Files.createTempFile(dir, jarName, ".part")
        try {
            val connection = URI(url).toURL().openConnection().apply {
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
        throw GradleException("无法从 $url 下载或缓存 $jarName。$hint", e)
    }
    cached
}

// Loom 1.19.1 拒绝 include(files(...))：文件依赖没有模块坐标。
// 给原件声明独立的 Gradle 变体；仅 include 解析它，不放入编译路径。
val roadArtifact = configurations.consumable("yuiroadClient") {
    outgoing.capability("moe.yui.road:yuiroad-fabric:$yuiroadVersion+mc$mc")
    outgoing.artifact(yuiroadJar)
}

dependencies {
    minecraft("com.mojang:minecraft:$mc")
    loomx.applyMojangMappings()
    modImplementation(libs.fabric.loader)
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApi")
    modImplementation(libs.fabric.kotlin)
    include(project(path = project.path, configuration = roadArtifact.name))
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
