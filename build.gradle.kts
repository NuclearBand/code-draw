import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.aware.RuntimeAware
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.5.0"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.tr0st"
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        pluginVerifier()
        testFramework(TestFrameworkType.Platform)
    }
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_25 }
}

intellijPlatform {
    buildSearchableOptions = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "262"
            untilBuild = provider { null }
        }
    }
    publishing {
        // Set ORG_GRADLE_PROJECT_marketplaceToken, see "My Tokens" in the JetBrains Marketplace profile.
        token = providers.gradleProperty("marketplaceToken")
    }
    signing {
        // Files made as described in https://plugins.jetbrains.com/docs/intellij/plugin-signing.html
        certificateChainFile = layout.file(providers.gradleProperty("signingCertificate").map(::File))
        privateKeyFile = layout.file(providers.gradleProperty("signingKey").map(::File))
        password = providers.gradleProperty("signingPassword")
    }
    pluginVerification {
        ides {
            // -PriderPath=... is passed by ./dev.sh verify
            providers.gradleProperty("riderPath").orNull?.let { local(file(it)) }
            create(IntelliJPlatformType.IntellijIdea, providers.gradleProperty("platformVersion"))
        }
    }
}

// The runtime bundled with the downloaded IDE does not work on NixOS, so run on the one Gradle itself uses (see dev.sh).
tasks.matching { it is RuntimeAware }.configureEach {
    (this as RuntimeAware).runtimeDirectory = layout.dir(providers.systemProperty("java.home").map(::File))
}

tasks.runIde {
    // No first-run dialogs in the sandbox IDE.
    jvmArgs(
        "-Didea.trust.all.projects=true",
        "-Didea.initially.ask.config=never",
        "-Djb.consents.confirmation.enabled=false",
        "-Djb.privacy.policy.text=<!--999.999-->",
        "-Dide.show.tips.on.startup.default.value=false",
    )
}
