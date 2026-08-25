import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm") version "2.1.20"
    id("org.jetbrains.intellij.platform") version "2.18.1"
}

group = "dev.jupyterspike"
version = "0.1.0"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        create(
            IntelliJPlatformType.fromCode(providers.gradleProperty("platformType").get()),
            providers.gradleProperty("platformVersion").get(),
        )
        testFramework(TestFrameworkType.JUnit5)
    }

    // PLATFORM adapter (porting plan, section 7): the one module besides the
    // root plugin allowed to depend on IntelliJ Platform. Everything it talks
    // to below the platform boundary comes through jupyter-application's
    // ports/use cases (and transitively jupyter-domain), never a raw
    // kotlinx-serialization DTO or ZMQ detail.
    //
    // Same coroutines-core exclusion reasoning as the root module: this
    // module is bundled into a real IntelliJ Platform classloader at runtime
    // (via the root plugin depending on it), which already supplies
    // kotlinx-coroutines-core -- declaring a second copy risks a classloader
    // conflict.
    implementation(project(":jupyter-application")) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }
    implementation(project(":jupyter-infrastructure")) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }
    // jupyter-application declares jupyter-domain as `implementation`, not
    // `api` -- it does not leak onto a consumer's compile classpath. This
    // module implements NotebookRepository (jupyter-domain) directly, so it
    // needs its own declaration, same as jupyter-application does for its
    // own domain usage.
    implementation(project(":jupyter-domain")) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }

    testImplementation(platform("org.junit:junit-bom:5.10.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Same as the root module: the IDE-bundled JUnit5 test bootstrap still
    // references JUnit4 rule types internally.
    testRuntimeOnly("junit:junit:4.13.2")
}

tasks.test {
    useJUnitPlatform()
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }
}
