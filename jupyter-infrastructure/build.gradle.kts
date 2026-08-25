plugins {
    kotlin("jvm") version "2.1.20"
    kotlin("plugin.serialization") version "2.1.20"
}

group = "dev.jupyterspike"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":jupyter-application"))

    // ZeroMQ transport for the Jupyter wire protocol. Pure Java, no native deps.
    implementation("org.zeromq:jeromq:0.6.0")

    // Sometimes bundled by the IDE depending on build; not relevant here since
    // this module never runs inside the IntelliJ Platform classloader, only
    // in the plugin module that depends on it. See that module's build script
    // for the runtime-classpath handling this requires.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Standalone module, no IntelliJ Platform to supply this -- same reasoning
    // as jupyter-application's own declaration.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")

    testImplementation(platform("org.junit:junit-bom:5.10.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
