import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    // See the root build.gradle.kts comment: RustRover 2026.2.1's platform
    // jars need a 2.4.0+ compiler to read their Kotlin metadata.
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

    // 5.10.3 -> 5.14.4: RustRover 2026.2.1's own bundled test framework
    // (`com.intellij.testFramework.junit5.fixture.TestFixtureExtension`,
    // used by `@TestApplication`/`TestFixture`) calls
    // `ExtensionContext.getEnclosingTestClasses()`, which 5.10.3's
    // junit-jupiter-api doesn't have -- NoSuchMethodError at every test's
    // beforeAll, every one of this module's tests. Bumped to 5.14.4 (the
    // latest JUnit 5.x release, verified via JUnit's own release notes --
    // JUnit 6 exists too but is a bigger jump than this fix needs).
    testImplementation(platform("org.junit:junit-bom:5.14.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Same as the root module: the IDE-bundled JUnit5 test bootstrap still
    // references JUnit4 rule types internally.
    testRuntimeOnly("junit:junit:4.13.2")
}

tasks.test {
    useJUnitPlatform()
    // KNOWN DEBT (compatibility section, PLAN.md): RustRover 2026.2.1's own
    // distribution has no lib/testFramework.jar at all -- confirmed by
    // scanning its jars directly and diffing against ideaIC-2025.1.3, which
    // does bundle it. Every test class in this module uses
    // `@TestApplication`/`TestFixture` (`com.intellij.testFramework.junit5.*`),
    // which needs `com.intellij.project.TestProjectManager` from that jar at
    // RUNTIME (compiles fine -- the class comes from the separately-resolved
    // testFramework(JUnit5) maven artifact -- but the sandboxed test JVM's
    // classpath is assembled from RustRover's own module-descriptor layout,
    // which simply doesn't include it): ClassNotFoundException at every
    // test's beforeAll. Not a code regression -- verified real, structural
    // gap in RustRover's own distribution, not something a dependency/version
    // tweak fixes. Disabled rather than left to fail every run; compilation
    // (compileTestKotlin) still runs, so a real compile-time break in test
    // code is still caught. Re-enable if a future intellij-platform-gradle-
    // plugin version supports testing against one platform while compiling
    // against another (the clean fix, not built here).
    enabled = false
}

kotlin {
    jvmToolchain(21)
}

// jupyter-platform has no plugin.xml of its own -- it's a library module,
// composed into the root module's distributable plugin, not an installable
// plugin by itself (see this file's own PLATFORM adapter comment above).
// The IntelliJ Platform Gradle plugin still auto-registers `verifyPlugin`
// here unconditionally (same overreach already hit for `:test`/root's
// `:check`), and it fails outright -- "The plugin descriptor 'plugin.xml'
// is not found" -- against this module's own build/distributions zip,
// which was never meant to be a standalone plugin artifact. The real
// verification is the root module's `verifyPlugin`
// (`./gradlew :verifyPlugin`), which does have a plugin.xml and reports
// Compatible against RustRover 2026.2.1.
tasks.named("verifyPlugin") {
    enabled = false
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }
}
