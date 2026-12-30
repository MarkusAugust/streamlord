description =
    "What Kotlin's Analysis API answers of the values and calls the Streamlord analysis asks about. One source for both " +
    "hosts: the IntelliJ plugin compiles it against the IDE's Analysis API, this module against Maven Central's."

dependencies {
    api(project(":streamlord-analysis"))
    compileOnly(libs.kotlin.analysis.api) { exclude(group = "org.lz4") }
    compileOnly(libs.bundles.analysis.fixes)

    testImplementation(libs.kotlin.analysis.api) { exclude(group = "org.lz4") }
    testRuntimeOnly(libs.bundles.analysis.fixes)
    // What the cases' code is compiled against: the session reads these jars off the test class path.
    testImplementation(project(":streamlord-kotlinx-html"))
    testImplementation(kotlin("test"))
}

kotlin.compilerOptions.optIn.addAll(
    "org.jetbrains.kotlin.analysis.api.KaExperimentalApi",
    "org.jetbrains.kotlin.analysis.api.KaPlatformInterface",
)

// A standalone session over a module's sources and its class path holds several hundred MB.
tasks.withType<Test>().configureEach {
    // The shared cases the answers are held to, which lie outside this module.
    inputs
        .dir(rootProject.layout.projectDirectory.dir("editors/vscode/test/fixtures/cases"))
        .withPropertyName("sharedCases")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    maxHeapSize = "1g"
    // One standalone session to a JVM: a second, after the first is let go, fails to start.
    forkEvery = 1
}
