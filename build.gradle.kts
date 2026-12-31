plugins {
    id("net.minecraftforge.gradle") version "6.0.25"
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

group   = "org.chunkjs"
version = "1.4.0"

base {
    archivesName.set("ChunkJS")
}

repositories {
    mavenCentral()
    maven {
        name = "Latvian (KubeJS)"
        url  = uri("https://maven.latvian.dev/releases")
        content {
            includeGroup("dev.latvian.mods")
            includeGroup("dev.latvian.apps")
        }
    }
    maven {
        name = "Latvian Mirror"
        url  = uri("https://maven.latvian.dev/mirror")
        content {
            includeGroup("dev.architectury")
        }
    }
}

dependencies {
    minecraft("net.minecraftforge:forge:1.20.1-47.4.0")

    implementation(fg.deobf("dev.latvian.mods:kubejs-forge:2001.6.5-build.16"))
    implementation(fg.deobf("dev.latvian.mods:rhino-forge:2001.2.2-build.17"))
    implementation(fg.deobf("dev.architectury:architectury-forge:9.2.14"))
}

minecraft {
    mappings("official", "1.20.1")

    runs {
        configureEach {
            property("mixin.env.remapRefMap", "true")
            property(
                "mixin.env.refMapRemappingFile",
                file("build/createSrgToMcp/output.srg").absolutePath
            )
        }
        create("client") {
            workingDirectory(file("run"))
            property("forge.logging.markers", "REGISTRIES")
            property("forge.logging.console.level", "debug")
            mods {
                create("chunkjs") { source(sourceSets.main.get()) }
            }
        }
        create("server") {
            workingDirectory(file("run_server"))
            property("forge.logging.markers", "REGISTRIES")
            property("forge.logging.console.level", "debug")
            args("--nogui")
            mods {
                create("chunkjs") { source(sourceSets.main.get()) }
            }
        }
    }
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release.set(17)
    }
}
