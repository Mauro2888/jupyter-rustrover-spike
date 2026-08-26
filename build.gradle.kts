import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType

plugins {
    // RustRover 2026.2.1's own platform jars (util-8.jar etc.) are compiled
    // with Kotlin metadata version 2.4.0 -- a 2.1.20 compiler can only read
    // up to 2.2.0, which fails compileKotlin with "incompatible version of
    // Kotlin" the moment platform code (e.g. kotlin.Unit from util-8.jar)
    // is referenced. Bumped to match, not guessed: 2.4.0 is the exact
    // compiler version JetBrains' own blog dates to their 2026-06 release,
    // consistent with what RustRover 2026.2 (released 2026-07) bundles.
    kotlin("jvm") version "2.4.0"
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
        pluginVerifier()
        // No testFramework(JUnit5) here: src/test/kotlin exists but is
        // empty, root has never had real tests (all coverage lives in
        // jupyter-domain/application/infrastructure/platform, each with its
        // own testFramework(JUnit5)). Removed rather than left in "just in
        // case" -- against RustRover 2026.2.1 it makes `:test`'s dependency
        // resolution crash outright (IdeLayoutIndexService/TestIdeTask
        // trying to resolve product-info.json from a transformed-IDE
        // directory Gradle never actually populates for a task with no
        // work to do -- a known intellij-platform-gradle-plugin/Gradle 9
        // interaction, also filed against 2024.2, so not RustRover-specific:
        // https://github.com/JetBrains/intellij-platform-gradle-plugin/issues/1999).
        // Add it back only alongside actual test sources at this module's
        // root.
    }

    // jupyter-application (PR 2) and jupyter-infrastructure (PR 3): the
    // ToolWindow talks to the kernel only through KernelGateway/the use
    // cases, never through ZMQ or jeromq/kotlinx-serialization directly --
    // those stay implementation details of jupyter-infrastructure, bundled
    // into this plugin transitively.
    // kotlinx-coroutines-core is supplied by the IntelliJ Platform at
    // runtime. jupyter-application/jupyter-infrastructure declare their own
    // real dependency on it (they must build/test standalone, outside the
    // IDE); without excluding it on both, that copy would also get bundled
    // into this plugin's distribution alongside the platform's own -- a
    // classloader conflict, the same category of problem kotlinx-
    // serialization-json caused before it was fully isolated to
    // jupyter-infrastructure.
    implementation(project(":jupyter-application")) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }
    implementation(project(":jupyter-infrastructure")) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }

    // jupyter-platform (PR 4): JupyterFileEditorProvider, registered below in
    // plugin.xml -- same coroutines-core exclusion reasoning as the other
    // two, it's the runtime host for this module's IntelliJ Platform classes.
    implementation(project(":jupyter-platform")) {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }

    // NOTE: kotlinx-coroutines is supplied by the IntelliJ Platform.
    // Never declare it here -- doing so causes classloader conflicts at runtime.
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    pluginConfiguration {
        name = "Jupyter Spike"
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }

    pluginVerification {
        ides {
            recommended()
        }
    }
}
