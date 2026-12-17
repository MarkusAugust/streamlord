import javax.inject.Inject

description = "Runs the Gradle plugin and the Maven plugin in projects of their own, with the check of this build. Never published."

fun jars(name: String) =
    configurations.create(name) {
        isCanBeConsumed = false
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    }

// What the plugin starts, where a project gets the published program.
val program = jars("program")

// What the tests' projects are compiled against.
val libraries = jars("libraries")

// The standard library the oldest Gradle runs the plugin on.
val oldestGradleKotlin = jars("oldestGradleKotlin").apply { isTransitive = false }

dependencies {
    program(project(":streamlord-check"))
    libraries(project(":streamlord-core"))
    // The DSL, so a page can be written as most are, and with it kotlinx.html.
    libraries(project(":streamlord-kotlinx-html"))
    oldestGradleKotlin("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.gradleOldestKotlin.get()}")

    testImplementation(gradleTestKit())
    testImplementation(kotlin("test"))
}

interface Archives {
    @get:Inject
    val operations: ArchiveOperations
}

// The Mavens the tests run, from Maven Central.
val mavens =
    listOf(libs.versions.maven.get(), libs.versions.mavenNewest.get(), libs.versions.mavenNext.get()).map { version ->
        val zip: FileCollection = configurations.detachedConfiguration(dependencies.create("org.apache.maven:apache-maven:$version:bin@zip"))
        val archives = objects.newInstance<Archives>()
        version to
            tasks.register<Sync>("maven${version.filter(Char::isLetterOrDigit)}") {
                from(zip.elements.map { files -> files.map { archives.operations.zipTree(it) } })
                into(layout.buildDirectory.dir("maven/$version"))
            }
    }

// Maven keeps what it has once fetched, and would run the check of an earlier build.
val forgetOwn = tasks.register<Delete>("forgetOwn") { delete(layout.buildDirectory.dir("maven-repository/no/sobernetics/streamlord")) }

tasks.test {
    dependsOn(forgetOwn)
    val mavenHomes = mavens.map { (version, task) -> dependsOn(task).let { layout.buildDirectory.dir("maven/$version/apache-maven-$version").get().asFile.path } }
    val mavenRepository = layout.buildDirectory.dir("maven-repository").get().asFile.path
    val ownVersion = version.toString()
    val plugin = gradle.includedBuild("gradle-plugin")
    dependsOn(plugin.task(":jar"), plugin.task(":check"))
    val jar = files(plugin.projectDir.resolve("build/libs/streamlord-gradle-$version.jar"))
    val given =
        mapOf<String, FileCollection>(
            "plugin" to jar,
            "program" to program,
            "libraries" to libraries,
            "gradle.oldest.kotlin" to oldestGradleKotlin,
        )
    for (files in given.values) inputs.files(files).withNormalizer(ClasspathNormalizer::class)
    // The program as it is published, with what it needs of this build's modules.
    val repository = rootProject.layout.buildDirectory.dir("tested-repository")
    for (module in listOf("streamlord-core", "streamlord-analysis", "streamlord-check", "streamlord-kotlinx-html", "streamlord-ktor", "streamlord-bom")) {
        dependsOn(":$module:publishMavenPublicationToTestedRepository")
        // What a project resolves of it besides its jar: a change there alone, a platform dropped,
        // runs the tests again.
        inputs
            .files(rootProject.layout.projectDirectory.dir("$module/build/publications/maven").asFileTree.matching { include("pom-default.xml", "module.json") })
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
    val repositoryPath = repository.get().asFile.path
    val kotlinVersions = listOf(libs.versions.kotlin.get(), libs.versions.kotlinFloor.get())
    val gradleOldest = libs.versions.gradleOldest.get()
    val gradleOldestKotlin = libs.versions.gradleOldestKotlin.get()
    // Handed over as text, so the task is told of them, or a change to one would leave it up to date.
    inputs.property("kotlinVersions", kotlinVersions)
    inputs.property("gradleOldest", gradleOldest)
    inputs.property("gradleOldestKotlin", gradleOldestKotlin)
    jvmArgumentProviders.add(
        CommandLineArgumentProvider {
            given.map { (name, files) -> "-D$name=${files.asPath}" } +
                listOf("-Drepository=$repositoryPath", "-Dmavens=${mavenHomes.joinToString(File.pathSeparator)}") +
                listOf("-Dmaven.repository=$mavenRepository", "-Down.version=$ownVersion", "-Dkotlin.new=${kotlinVersions[0]}", "-Dkotlin.old=${kotlinVersions[1]}") +
                listOf("-Dgradle.oldest=$gradleOldest", "-Dgradle.oldest.kotlin.version=$gradleOldestKotlin")
        },
    )
}
