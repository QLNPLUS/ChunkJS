plugins {
    id("java-library")
    id("net.neoforged.moddev.legacyforge") version "2.0.150"
}

stonecutter {
    constants["forge"] = true
    constants["neoforge"] = false
}

val mcVersion: String = property("minecraft_version").toString()
val jdkVersion: Int = property("java_version").toString().toInt()
val loaderVersion: String = property("forge_version").toString()
val kjsVersion: String = property("kubejs_version").toString()
val rhinoVer: String = property("rhino_version").toString()
val archVer: String = property("architectury_version").toString()

group = property("mod_group").toString()
version = property("mod_version").toString()

base {
    archivesName.set("ChunkJS-$mcVersion-forge")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(jdkVersion))
    }
}

repositories {
    mavenCentral()
    maven {
        name = "Latvian (KubeJS)"
        url = uri("https://maven.latvian.dev/releases")
        content {
            includeGroup("dev.latvian.mods")
            includeGroup("dev.latvian.apps")
        }
    }
    maven {
        name = "Latvian Mirror"
        url = uri("https://maven.latvian.dev/mirror")
        content {
            includeGroup("dev.architectury")
        }
    }
}

dependencies {
    implementation("dev.latvian.mods:kubejs-forge:$kjsVersion")
    implementation("dev.latvian.mods:rhino-forge:$rhinoVer")
    implementation("dev.architectury:architectury-forge:$archVer")
}

legacyForge {
    // Explicit setter call: `version = ...` inside this lambda would assign the project version.
    setVersion("$mcVersion-$loaderVersion")

    runs {
        create("client") {
            client()
            gameDirectory.set(file("run"))
        }
        create("server") {
            server()
            programArgument("--nogui")
            gameDirectory.set(file("run_server"))
        }
    }

    mods {
        create("chunkjs") {
            sourceSet(sourceSets.main.get())
        }
    }
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release.set(jdkVersion)
    }
    processResources {
        val props = mapOf(
            "mod_version" to project.version.toString(),
            "mod_authors" to project.property("mod_authors").toString(),
            "pack_format" to "15",
        )
        inputs.properties(props)
        filesMatching(listOf("META-INF/mods.toml", "pack.mcmeta")) { expand(props) }
        exclude("META-INF/neoforge.mods.toml")
    }
}
