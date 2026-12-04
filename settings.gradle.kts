pluginManagement {
    // The Gradle plugin, which the demo applies as any project does.
    includeBuild("gradle-plugin")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "streamlord"

include(
    "demo",
    "docs-samples",
    "gradle-plugin-test",
    "rewrite-probes",
    "streamlord-core",
    "streamlord-analysis",
    "streamlord-semantics",
    "streamlord-check",
    "streamlord-html",
    "streamlord-html-pro",
    "streamlord-json-kotlinx",
    "streamlord-json-jackson",
    "streamlord-json-jackson2",
    "streamlord-ktor",
    "streamlord-spring",
    "streamlord-test",
)

// The analysis compiled to JavaScript for the VS Code extension. Never published.
include("analysis-js")
project(":analysis-js").projectDir = file("editors/vscode/analysis-js")

apply(from = "gradle/build-tool-floors.settings.gradle.kts")
