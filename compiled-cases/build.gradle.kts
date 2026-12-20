description =
    "Compiles and runs the shared tables the analysis reads Kotlin by, to hold each to what the Kotlin compiler does. Never published."

val generator: SourceSet by sourceSets.creating

dependencies {
    "generatorImplementation"(project(":streamlord-core"))
    testImplementation(project(":streamlord-core"))
    testImplementation(project(":streamlord-kotlinx-html"))
    testImplementation(kotlin("test"))
}

kotlin.compilerOptions.optIn.add("no.sobernetics.streamlord.core.InternalStreamlordApi")

/*
 * The cases are text. Each value of nullable-values.json is written as a function the compiler types,
 * so the test can ask whether it may be null, and each file of call-resolution.json and helper-calls.json
 * as a file of its own package, so the test can run it.
 */
val cases = rootProject.layout.projectDirectory.dir("editors/vscode/test/fixtures/cases")
val probes = layout.buildDirectory.dir("generated/probes")
val generateProbes =
    tasks.register<JavaExec>("generateProbes") {
        description = "Writes each value of the table as Kotlin the test compiles."
        group = "build"
        classpath = generator.runtimeClasspath
        mainClass.set("no.sobernetics.streamlord.probes.GenerateKt")
        inputs
            .files(cases.file("nullable-values.json"), cases.file("call-resolution.json"), cases.file("helper-calls.json"))
            .withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.dir(probes)
        args(cases.asFile.path, probes.get().asFile.path)
    }

kotlin.sourceSets.test {
    kotlin.srcDir(generateProbes.map { probes })
}
// The tables' code is written as a user writes it, a result left unused among it: what the build asks of
// it is what Kotlin types and calls, so Kotlin's warning on an unused result is not theirs to obey.
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileTestKotlin") {
    compilerOptions.freeCompilerArgs.addAll(
        "-Xwarning-level=RETURN_VALUE_NOT_USED:disabled",
        "-Xwarning-level=RETURN_VALUE_NOT_USED_COERCION:disabled",
    )
}
