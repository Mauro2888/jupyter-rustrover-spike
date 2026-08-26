plugins {
    // Kept in lockstep with jupyter-platform/root -- see their comment:
    // RustRover 2026.2.1 needs a 2.4.0+ compiler.
    kotlin("jvm") version "2.4.0"
}

group = "dev.jupyterspike"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":jupyter-domain"))

    // See jupyter-domain's own comment: kotlin.stdlib.default.dependency =
    // false (gradle.properties) is meant for root/jupyter-platform, applies
    // repo-wide, needs restoring explicitly in every standalone module.
    implementation(kotlin("stdlib"))

    // jupyter-domain's own kotlinx-coroutines-core is `implementation`, so it
    // does not leak onto this module's compile classpath -- Flow/suspend
    // usage here needs its own declaration, same real (non-platform-bundled)
    // dependency as jupyter-domain, same version for consistency.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")

    testImplementation(platform("org.junit:junit-bom:5.14.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
