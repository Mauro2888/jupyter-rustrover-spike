plugins {
    // Kept in lockstep with jupyter-platform/root -- see their comment:
    // RustRover 2026.2.1 needs a 2.4.0+ compiler. This module doesn't touch
    // IntelliJ Platform classes itself, but a mixed-version multi-module
    // build is its own source of confusion not worth introducing.
    kotlin("jvm") version "2.4.0"
    kotlin("plugin.serialization") version "2.4.0"
}

group = "dev.jupyterspike"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    // kotlin.stdlib.default.dependency = false (gradle.properties) is meant
    // for root/jupyter-platform (real IntelliJ Platform dependents, which
    // must not bundle a second stdlib alongside the IDE's own) but applies
    // repo-wide, so this standalone module needs its stdlib back explicitly
    // -- without it, the only stdlib on the classpath was whatever
    // kotlinx-coroutines-core:1.9.0 pulls in transitively (a much older,
    // pre-2.x one), missing runtime support (e.g. kotlin.coroutines.jvm.
    // internal.SpillingKt) that suspend-function bytecode compiled by the
    // 2.4.0 compiler (see the plugins block) actually calls into --
    // NoClassDefFoundError at every suspend call, first caught by this
    // module's own test suite against RustRover 2026.2.1.
    implementation(kotlin("stdlib"))

    // Unlike the root (plugin) module, this module is standalone: there is no
    // IntelliJ Platform to supply kotlinx-coroutines at runtime, so it is a
    // real dependency here, not something borrowed from a host classloader.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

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
