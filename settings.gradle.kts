rootProject.name = "jupyter-rustrover-spike"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        maven("https://cache-redirector.jetbrains.com/intellij-dependencies")
    }
}

// jupyter-domain has zero IntelliJ Platform dependency by design (see
// jupyter-jetbrains-porting-plan.md, PR 1) -- it must be able to build and
// test standalone, independent of the root project's IntelliJ Platform build.
include(":jupyter-domain")

// jupyter-application (PR 2): depends only on jupyter-domain, same zero
// IntelliJ Platform / Swing rule.
include(":jupyter-application")
