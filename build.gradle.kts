import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm") version "2.1.20"
    kotlin("plugin.serialization") version "2.1.20"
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

    // jupyter-infrastructure (PR 3): ConnectionInfo/MessageCodec/
    // PythonInterpreterResolver moved there. dev.jupyterspike.kernel.
    // KernelClient (this module) still imports them directly for now --
    // it's being replaced by JupyterKernelGateway later in this same PR,
    // at which point this whole dev.jupyterspike.kernel package, and the
    // explicit jeromq/serialization deps below, go away.
    implementation(project(":jupyter-infrastructure")) {
        // kotlinx-coroutines-core is supplied by the IntelliJ Platform at
        // runtime. jupyter-infrastructure declares its own real dependency
        // on it (it must build/test standalone, outside the IDE); without
        // this exclude, that copy would also get bundled into this plugin's
        // distribution alongside the platform's own -- a classloader
        // conflict, the same category of problem the kotlinx-serialization-
        // json comment below already warns about.
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    }

    // ZeroMQ transport for the Jupyter wire protocol. Pure Java, no native deps.
    implementation("org.zeromq:jeromq:0.6.0")

    // NOTE: kotlinx-coroutines is supplied by the IntelliJ Platform.
    // Never declare it here -- doing so causes classloader conflicts at runtime.
    //
    // kotlinx-serialization-json is *sometimes* bundled depending on IDE build.
    // If you hit a NoSuchMethodError at runtime, change this to compileOnly.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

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
