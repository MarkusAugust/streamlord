description = "Runs the Gradle plugin in projects of their own, with the check of this build. Never published."

fun jars(name: String) =
    configurations.create(name) {
        isCanBeConsumed = false
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    }

// What the plugin starts, where a project gets the published program.
val program = jars("program")

// What the tests' projects are compiled against.
val libraries = jars("libraries")

dependencies {
    program(project(":streamlord-check"))
    libraries(project(":streamlord-core"))

    testImplementation(gradleTestKit())
    testImplementation(kotlin("test"))
}

tasks.test {
    val plugin = gradle.includedBuild("gradle-plugin")
    dependsOn(plugin.task(":jar"), plugin.task(":check"))
    val jar = files(plugin.projectDir.resolve("build/libs/streamlord-gradle-$version.jar"))
    val given = mapOf<String, FileCollection>("plugin" to jar, "program" to program, "libraries" to libraries)
    for (files in given.values) inputs.files(files).withNormalizer(ClasspathNormalizer::class)
    // The program as it is published, with what it needs of this build's modules.
    val repository = rootProject.layout.buildDirectory.dir("tested-repository")
    for (module in listOf("streamlord-core", "streamlord-analysis", "streamlord-check")) {
        dependsOn(":$module:publishMavenPublicationToTestedRepository")
    }
    val repositoryPath = repository.get().asFile.path
    val kotlinVersions = listOf(libs.versions.kotlin.get(), libs.versions.kotlinFloor.get())
    jvmArgumentProviders.add(
        CommandLineArgumentProvider {
            given.map { (name, files) -> "-D$name=${files.asPath}" } +
                listOf("-Drepository=$repositoryPath", "-Dkotlin.new=${kotlinVersions[0]}", "-Dkotlin.old=${kotlinVersions[1]}")
        },
    )
}
