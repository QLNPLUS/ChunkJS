plugins {
    id("java-library")
    id("net.neoforged.moddev") version "2.0.148"
}

stonecutter {
    constants["forge"] = false
    constants["neoforge"] = true
}

val mcVersion: String = property("minecraft_version").toString()
val jdkVersion: Int = property("java_version").toString().toInt()
val neoVer: String = property("neo_version").toString()
val kjsVersion: String = property("kubejs_version").toString()
val rhinoVer: String = property("rhino_version").toString()

group = property("mod_group").toString()
version = property("mod_version").toString()

base {
    archivesName.set("ChunkJS-$mcVersion-neoforge")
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
}

dependencies {
    // KubeJS is provided by the modpack at runtime; it is only needed on the dev classpath.
    implementation("dev.latvian.mods:kubejs-neoforge:$kjsVersion") {
        isTransitive = false
    }
    implementation("dev.latvian.mods:rhino:$rhinoVer")
}

neoForge {
    version = neoVer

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

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(jdkVersion)
}

tasks.processResources {
    val props = mapOf(
        "mod_version" to project.version.toString(),
        "mod_authors" to project.property("mod_authors").toString(),
        "pack_format" to "34",
    )
    inputs.properties(props)
    filesMatching(listOf("META-INF/neoforge.mods.toml", "pack.mcmeta")) { expand(props) }
    exclude("META-INF/mods.toml")
}
