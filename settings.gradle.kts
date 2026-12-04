pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/")
        maven("https://maven.kikugie.dev/releases")
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.9.8"
    id("dev.kikugie.loom-back-compat") version "0.4.3"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://maven.fabricmc.net/")
    }
}

rootProject.name = "TSLmod"
include("mod")
val minecraftVersions = file("gradle/minecraft-targets.tsv").readLines().map { it.substringBefore('\t') }
stonecutter {
    create(":mod") {
        versions(*minecraftVersions.toTypedArray())
        vcsVersion = "26.3"
    }
}
