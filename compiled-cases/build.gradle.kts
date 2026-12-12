description =
    "Compiles and runs the shared tables the analysis reads Kotlin by, to hold each to what the Kotlin compiler does. Never published."

val generator: SourceSet by sourceSets.creating

dependencies {
    "generatorImplementation"(project(":streamlord-core"))
    testImplementation(project(":streamlord-core"))
    testImplementation(kotlin("test"))
}

kotlin.compilerOptions.optIn.add("io.github.markusaugust.streamlord.core.InternalStreamlordApi")

/*
 * The cases are text. Each value of nullable-values.json is written as a function the compiler types,
 * so the test can ask whether it may be null. Each call of call-resolution.json is a file of its own,
 * run, so the test can ask which function Kotlin calls.
 */
val cases = rootProject.layout.projectDirectory.dir("editors/vscode/test/fixtures/cases")
val probes = layout.buildDirectory.dir("generated/probes")
val generateProbes =
    tasks.register<JavaExec>("generateProbes") {
        description = "Writes each value and each call of the tables as Kotlin the test compiles."
        group = "build"
        classpath = generator.runtimeClasspath
        mainClass.set("io.github.markusaugust.streamlord.probes.GenerateKt")
        inputs
            .files(
                cases.file("nullable-values.json"),
                cases.file("call-resolution.json"),
            )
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
