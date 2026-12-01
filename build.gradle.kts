import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "me.prodoelmit"
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

val idePath = providers.gradleProperty("idePath").map {
    it.replaceFirst(Regex("^~"), System.getProperty("user.home"))
}

dependencies {
    intellijPlatform {
        local(idePath)
        bundledPlugin("com.intellij.mcpServer")
        testFramework(TestFrameworkType.Platform)
    }

    implementation("org.jetbrains:markdown:0.7.3") {
        exclude(group = "org.jetbrains.kotlin")
    }

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.opentest4j:opentest4j:1.3.0")
}

kotlin {
    jvmToolchain(25)
}

// Tests must not write question feeds into the home directory.
tasks.test {
    systemProperty("codejourney.feed.dir", layout.buildDirectory.dir("test-feed").get().asFile.path)
}

intellijPlatform {
    buildSearchableOptions = false

    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263.7307"
            untilBuild = "263.*"
        }
    }
}
