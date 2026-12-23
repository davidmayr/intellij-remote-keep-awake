plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.davidmayr"
version = providers.gradleProperty("pluginVersion").getOrElse("1.0.1")

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        val localIdePath = providers.gradleProperty("localIdePath").orNull
        if (!localIdePath.isNullOrBlank()) {
            local(localIdePath)
        } else {
            intellijIdea("2026.3.2")
        }
    }
}

tasks {
    withType<JavaCompile>().configureEach {
        options.release.set(25)
    }
}

intellijPlatform {
    buildSearchableOptions = false

    pluginConfiguration {
        name = "Remote Dev Keep Awake"
        ideaVersion {
            sinceBuild = "263.0"
        }
    }
}
