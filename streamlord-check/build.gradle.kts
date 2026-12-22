description =
    "Streamlord Check: the check of checkProject as a program of its own, which knows the type of every value from Kotlin's Analysis API. " +
    "A build starts it; nothing of it belongs on an application's class path."

dependencies {
    implementation(project(":streamlord-analysis"))
    implementation(libs.kotlin.analysis.api) { exclude(group = "org.lz4") }
    // Direct, so that Maven, which takes the nearest version and not the highest, starts the program on them too.
    runtimeOnly(libs.bundles.analysis.fixes)
    compileOnly(libs.maven.core)

    testImplementation(kotlin("test"))
}

// What the code of the tests' projects is compiled against, which is nothing of the program's own.
val checked =
    configurations.create("checked") {
        isCanBeConsumed = false
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    }

dependencies {
    checked(project(":streamlord-kotlinx-html"))
    checked(libs.jetbrains.annotations)
    // A page that imports Ktor's routing by name, whose get and post take no call the DSL's helpers take.
    checked(libs.ktor.server.core)
    // A route that reads its signals and answers with Streamlord's Ktor calls, `call.respondDatastar { }`.
    checked(project(":streamlord-ktor"))
}

// The jar is a Maven plugin too, whose descriptor names its own version.
tasks.processResources {
    val own = version.toString()
    inputs.property("version", own)
    filesMatching("META-INF/maven/plugin.xml") { filter { it.replace("@version@", own) } }
    // What `explain` prints is the page of editor messages itself, so the two cannot say different things.
    from(rootProject.layout.projectDirectory.file("docs/src/content/docs/messages.md")) { into("no/sobernetics/streamlord/check") }
}

// The program is started on the class path its POM gives it, not on the tests' own.
tasks.test {
    val program: FileCollection = sourceSets.main.get().runtimeClasspath
    val libraries: FileCollection = checked
    inputs.files(program, libraries).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dprogram=${program.asPath}", "-Dchecked=${libraries.asPath}") })
}

// The answers of Kotlin's Analysis API: streamlord-semantics' source, compiled in here as it is into the IntelliJ plugin.
kotlin.sourceSets["main"].kotlin.srcDir("../streamlord-semantics/src/main/kotlin")

kotlin {
    // The one the Analysis API is built with. Maven takes the nearest version, not the highest, so a lower one
    // in this POM would stand beside its kotlin-reflect, and the program would not start.
    coreLibrariesVersion = libs.versions.analysisApiStdlib.get()
    compilerOptions {
        apiVersion.set(
            org.jetbrains.kotlin.gradle.dsl.KotlinVersion
                .fromVersion(
                    libs.versions.analysisApiStdlib
                        .get()
                        .substringBeforeLast('.'),
                ),
        )
        optIn.addAll("org.jetbrains.kotlin.analysis.api.KaExperimentalApi", "org.jetbrains.kotlin.analysis.api.KaPlatformInterface")
    }
}
