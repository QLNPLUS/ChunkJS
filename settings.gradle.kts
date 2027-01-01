pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        maven {
            name = "Forge"
            url = uri("https://maven.minecraftforge.net/")
        }
        maven {
            name = "NeoForged"
            url = uri("https://maven.neoforged.net/releases/")
        }
        maven {
            name = "Kikugie"
            url = uri("https://maven.kikugie.dev/releases")
        }
        maven {
            name = "Parchment"
            url = uri("https://maven.parchmentmc.org/")
        }
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.9.8"
}

rootProject.name = "chunkjs"

stonecutter {
    kotlinController = true
    centralScript = "build.gradle.kts"
    create(rootProject) {
        version("1.20.1-forge", "1.20.1").buildscript("build-forge.gradle.kts")
        version("1.21.1-neoforge", "1.21.1").buildscript("build-neoforge.gradle.kts")
        vcsVersion = "1.20.1-forge"
    }
}
