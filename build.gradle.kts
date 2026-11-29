plugins {
    base
    alias(libs.plugins.kotlin.jvm) apply false
}

fun git(vararg args: String) = providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim()
val tags = git("tag", "--points-at", "HEAD", "--list", "v*").lines().filter(String::isNotEmpty)
if (tags.isNotEmpty()) {
    require(tags.size == 1) { "HEAD 上有多个版本 tag：$tags" }
    val release = tags.single().removePrefix("v")
    val baseVersion = version.toString().removeSuffix("-SNAPSHOT")
    require(release.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?")) &&
        (release == baseVersion || release.startsWith("$baseVersion-"))) {
        "Git tag ${tags.single()} 与项目版本 $version 不一致"
    }
    version = release
}

tasks.register("printVersion") {
    val buildVersion = project.version.toString()
    doLast { println(buildVersion) }
}

subprojects {
    group = rootProject.group
    version = rootProject.version
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> { jvmToolchain(25) }
        tasks.withType<JavaCompile>().configureEach { options.release.set(25) }
        dependencies {
            add("testImplementation", platform(rootProject.libs.junit.bom))
            add("testImplementation", "org.junit.jupiter:junit-jupiter")
            add("testImplementation", rootProject.libs.kotlin.test)
            add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")
        }
        tasks.withType<Test>().configureEach { useJUnitPlatform() }
        rootProject.tasks.named("build") { dependsOn(this@subprojects.tasks.named("build")) }
    }
}
