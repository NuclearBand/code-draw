import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    application
}

repositories { mavenCentral() }

dependencies {
    implementation(project(":core"))
    implementation(kotlin("stdlib"))
    implementation("com.google.code.gson:gson:2.13.2")
    testImplementation("junit:junit:4.13.2")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

version = providers.gradleProperty("pluginVersion").get()

distributions.main { distributionBaseName = "code-draw-cli" }
tasks.distTar {
    compression = Compression.GZIP
    archiveExtension = "tar.gz"
}

application {
    applicationName = "code-draw"
    mainClass = "io.github.tr0st.codedraw.cli.MainKt"
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true", "-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-Xshare:auto")
}
