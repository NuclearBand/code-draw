import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { kotlin("jvm") }

repositories { mavenCentral() }

dependencies {
    // In the IDE both come from the platform.
    for (scope in listOf("compileOnly", "testImplementation")) {
        add(scope, kotlin("stdlib"))
        add(scope, "com.google.code.gson:gson:2.13.2")
    }
    testImplementation("junit:junit:4.13.2")
}

// Java 17, so that the command line tool runs on the system Java and not only on the one from the IDE.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }
