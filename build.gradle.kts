plugins {
    base
    alias(libs.plugins.kotlin.jvm) apply false
}

val tags = providers.exec { commandLine("git", "tag", "--points-at", "HEAD", "--list", "v*") }
    .standardOutput.asText.get().trim().lines().filter(String::isNotEmpty)
require(tags.size <= 1) { "HEAD 上有多个版本 tag：$tags" }
tags.singleOrNull()?.let { tag ->
    val release = tag.removePrefix("v")
    val baseVersion = version.toString().removeSuffix("-SNAPSHOT")
    require(release.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?")) &&
        (release == baseVersion || release.startsWith("$baseVersion-"))) {
        "Git tag $tag 与项目版本 $version 不一致"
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
        rootProject.tasks.named("build") { dependsOn(this@subprojects.tasks.named("build")) }
    }
}
