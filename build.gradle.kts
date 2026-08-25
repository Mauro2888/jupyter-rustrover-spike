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
        pluginVerifier()
        testFramework(TestFrameworkType.JUnit5)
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

    // testFramework(JUnit5) above wires the IDE-bundled JUnit5 bootstrap jars;
    // it does not put junit-jupiter on the compile classpath, hence this too.
    //
    // No kotlinx-coroutines-test: kotlinx-coroutines-core already resolves onto
    // the test classpath transitively from the platform dependency above, and
    // adding a second coroutines artifact risks the same version clash the
    // implementation() comment above warns about.
    testImplementation(platform("org.junit:junit-bom:5.10.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // The IDE-bundled JUnit5 test bootstrap (com.intellij.testFramework.junit5.*)
    // still references JUnit4 rule types internally; without this the sandboxed
    // test JVM fails to start with NoClassDefFoundError: org/junit/rules/TestRule.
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
