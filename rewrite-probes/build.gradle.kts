description =
    "Compiles HTML strings as they are written and as each fix of the analysis leaves them, and runs both. " +
        "Never published; it holds every rewrite to what the Kotlin compiler and core's interpolate make of it."

val generator: SourceSet by sourceSets.creating

dependencies {
    "generatorImplementation"(project(":streamlord-analysis"))
    testImplementation(project(":streamlord-core"))
    testImplementation(kotlin("test"))
}

kotlin.compilerOptions.optIn.add("io.github.markusaugust.streamlord.core.InternalStreamlordApi")

/*
 * The cases are text: rewrite-probes.json and every cell of value-matrix.json, for which the
 * generator asks the analysis for each fix and each context action and writes the function before
 * and after each as Kotlin, which the test source set compiles against core. A fix that leaves code
 * the compiler refuses fails the build there, with the case named in the file. Each value of
 * nullable-values.json is written as a function the compiler types, so the test can ask whether it
 * may be null. Each call of call-resolution.json is a file of its own, run, so the test can ask which
 * function Kotlin calls.
 */
val cases = rootProject.layout.projectDirectory.dir("editors/vscode/test/fixtures/cases")
val probes = layout.buildDirectory.dir("generated/probes")
val generateProbes =
    tasks.register<JavaExec>("generateProbes") {
        description = "Writes each probe before and after every fix the analysis offers for it."
        group = "build"
        classpath = generator.runtimeClasspath
        mainClass.set("io.github.markusaugust.streamlord.probes.GenerateKt")
        inputs
            .files(
                cases.file("rewrite-probes.json"),
                cases.file("value-matrix.json"),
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
// The cases are code as a user writes it, `name.length` as a statement among it; what the build asks
// of them is whether each fix compiles, so Kotlin's warning on an unused result is not theirs to obey.
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileTestKotlin") {
    compilerOptions.freeCompilerArgs.addAll(
        "-Xwarning-level=RETURN_VALUE_NOT_USED:disabled",
        "-Xwarning-level=RETURN_VALUE_NOT_USED_COERCION:disabled",
    )
}
