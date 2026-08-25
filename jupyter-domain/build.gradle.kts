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
    // Unlike the root (plugin) module, this module is standalone: there is no
    // IntelliJ Platform to supply kotlinx-coroutines at runtime, so it is a
    // real dependency here, not something borrowed from a host classloader.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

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
