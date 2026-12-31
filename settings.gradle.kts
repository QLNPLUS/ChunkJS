pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        maven {
            name = "Forge"
            url  = uri("https://maven.minecraftforge.net/")
        }
        maven {
            name = "Parchment"
            url  = uri("https://maven.parchmentmc.org/")
        }
    }
}

rootProject.name = "chunkjs"
