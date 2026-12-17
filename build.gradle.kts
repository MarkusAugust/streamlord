import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsRootPlugin

import com.vanniktech.maven.publish.JavaPlatform
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.maven.publish) apply false
    alias(libs.plugins.dokka) apply false
}

/*
 * Kotlin/JS writes an npm workspace for `:analysis-js` and names it with this project's version as
 * it stands when the plugin is applied. Nothing of it is published, so it is applied here under a
 * fixed one, and kotlin-js-store/package-lock.json does not change with a release.
 */
run {
    val released = version
    version = "0.0.0"
    apply<NodeJsRootPlugin>()
    version = released
}

// The oldest Kotlin a consumer may compile with; see compilerOptions below.
val kotlinFloor: String = libs.versions.kotlinFloor.get()

/*
 * Modules that exist for the build itself and never leave it. They are not published and not held
 * to explicit API mode; a warning fails them as it fails the rest.
 */
val internalModules = setOf("docs-samples", "demo", "build-plugin-tests", "compiled-cases", "streamlord-semantics")

/*
 * The program a build runs, published to be started and never compiled against: no API to hold
 * still, and the standard library its own dependencies ask for, not the oldest a consumer has.
 */
val programModules = setOf("streamlord-check")

// What build-plugin-tests runs as published: the check, and libraries of two releases side by side.
val testedModules = setOf("streamlord-core", "streamlord-analysis", "streamlord-check", "streamlord-kotlinx-html", "streamlord-ktor")
val testedRepository: Action<MavenArtifactRepository> =
    Action {
        name = "tested"
        url = uri(rootProject.layout.buildDirectory.dir("tested-repository"))
    }

// The modules an application compiles against, which streamlord-bom holds at one version.
val libraryModules =
    subprojects.map { it.name }.filter { it !in internalModules + programModules + setOf("analysis-js", "streamlord-bom") }

/*
 * The forge that shapes every module of Streamlord.
 *
 * Every subproject is a Kotlin/JVM library built for Java 17 (the oldest realm
 * both Ktor 3 and Spring Framework 7 still tolerate), compiled in explicit API
 * mode so that nothing leaves the walls of a module by accident.
 */
subprojects {
    // Kotlin/JS, configured in its own build file; nothing below applies to it.
    if (name == "analysis-js") return@subprojects

    /*
     * The libraries at one version: an application imports it to name them without one, and each
     * library depends on it, so Gradle raises all of them to the newest any of them asks for and
     * never runs one on another's core of a release it was not built with.
     */
    if (name == "streamlord-bom") {
        apply(plugin = "java-platform")
        apply(plugin = "com.vanniktech.maven.publish")
        group = rootProject.group
        version = rootProject.version
        libraryModules.forEach { dependencies.constraints.add("api", project(":$it")) }
        extensions.configure<MavenPublishBaseExtension> {
            publishToMavenCentral(automaticRelease = true)
            if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
            configure(JavaPlatform())
            coordinates(rootProject.group.toString(), project.name, rootProject.version.toString())
            pom { streamlordPom(project) }
        }
        extensions.configure<PublishingExtension> { repositories.maven(testedRepository) }
        return@subprojects
    }

    val internal = name in internalModules
    val program = name in programModules
    val library = !internal && !program

    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "java-library")
    if (!internal) apply(plugin = "com.vanniktech.maven.publish")
    if (library) dependencies { "api"(platform(project(":streamlord-bom"))) }
    if (!internal) apply(plugin = "org.jetbrains.dokka")
    // The API the modules share among themselves is opt-in and no application's to call. Two packages
    // hold nothing else and stay out of the published reference; elsewhere it appears there marked
    // with InternalStreamlordApi, which is documented for that.
    if (!internal) {
        extensions.configure<org.jetbrains.dokka.gradle.DokkaExtension> {
            dokkaSourceSets.configureEach {
                perPackageOption {
                    matchingRegex.set("""io\.github\.markusaugust\.streamlord\.core\.(client|catalog)""")
                    suppress.set(true)
                }
            }
        }
    }

    group = rootProject.group

    // MIT asks that the notice and the licence text travel with every copy, and a jar is a copy.
    tasks.withType<Jar>().configureEach {
        from(rootProject.layout.projectDirectory.file("LICENSE")) { into("META-INF") }
    }
    version = rootProject.version

    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
        /*
         * Published modules are held to explicit API mode, which makes every public declaration
         * a decision, and to the dump in api/<module>.api, which makes every change to one visible.
         *
         * A default parameter added to a public function compiles for every caller and still
         * removes the JVM signature that code compiled against the previous version calls, which
         * surfaces as NoSuchMethodError at runtime and never at compile time. `check` compares
         * the dump with the code and turns that into a red build; after an intended change,
         * `./gradlew updateKotlinAbi` rewrites the dump, and the diff is reviewed with the rest.
         * What carries InternalStreamlordApi is left out: it is no application's to call, and the
         * modules that call it are held at one release by streamlord-bom where a build names it,
         * as the install page has every build do, so the dump holds what an application may call.
         */
        if (library) {
            explicitApi()
            @OptIn(ExperimentalAbiValidation::class)
            abiValidation {
                filters { exclude { annotatedWith.add("io.github.markusaugust.streamlord.core.InternalStreamlordApi") } }
            }
        }
        jvmToolchain(21)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            allWarningsAsErrors.set(true)
            freeCompilerArgs.addAll("-Xjdk-release=17", "-Xjsr305=strict")
            // The API the modules share among themselves. The samples and the demo stand for an
            // application's code, so they compile without it, as an application would.
            if (name !in setOf("docs-samples", "demo", "build-plugin-tests", "compiled-cases")) optIn.add("io.github.markusaugust.streamlord.core.InternalStreamlordApi")
            /*
             * A Kotlin compiler reads metadata at most one version ahead of its own, so modules
             * built by this Kotlin at its own level would refuse to compile in a project on the
             * Kotlin Spring Boot 4.1 manages. Built to that level instead, and with that standard
             * library in the POM; docs-samples' checkKotlinFloor compiles against them with it.
             *
             * The demo is never published, but that floor compile reads it too: the front page's
             * transcript is made by the service's own handler. So it is built to the same level.
             */
            if (library || name == "demo") {
                val floor = KotlinVersion.fromVersion(kotlinFloor.substringBeforeLast('.'))
                languageVersion.set(floor)
                apiVersion.set(floor)
                // Where an annotation on a constructor property lands by default from Kotlin 2.4,
                // the parameter and the field, as the modules built at 2.4 had it.
                freeCompilerArgs.add("-Xannotation-default-target=param-property")
            }
        }
        if (library) coreLibrariesVersion = kotlinFloor
    }

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(17)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging {
            events("failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }

    if (internal) return@subprojects

    // A stable module name for a consumer on the module path, so the jar does not take its file name.
    // It is the package the module holds, which for the two kotlinx.html modules is not their name.
    val rootPackage =
        when (project.name) {
            "streamlord-kotlinx-html" -> "html"
            "streamlord-kotlinx-html-datastar-pro" -> "html.pro"
            else -> project.name.removePrefix("streamlord-").replace('-', '.')
        }
    tasks.withType<Jar>().matching { it.name == "jar" }.configureEach {
        manifest.attributes("Automatic-Module-Name" to "io.github.markusaugust.streamlord.$rootPackage")
    }

    // The javadoc jar is the publish plugin's own task, which the Jar rule above does not reach.
    tasks.withType<com.vanniktech.maven.publish.tasks.JavadocJar>().configureEach {
        from(rootProject.layout.projectDirectory.file("LICENSE")) { into("META-INF") }
    }

    // Published where build-plugin-tests reads it; see testedModules.
    if (name in testedModules) extensions.configure<PublishingExtension> { repositories.maven(testedRepository) }

    /*
     * Maven Central, through Sonatype's Central Portal. Credentials and the signing key come
     * from CI secrets as Gradle properties (ORG_GRADLE_PROJECT_mavenCentralUsername etc.);
     * without them the build still runs, only publishing does not.
     */
    extensions.configure<MavenPublishBaseExtension> {
        publishToMavenCentral(automaticRelease = true)
        if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
        /*
         * A real API reference in the javadoc jar, not an empty one.
         *
         * Every module carried JavadocJar.Empty() until now, which meant javadoc.io showed a
         * blank page for a library whose source holds 445 KDoc blocks. IntelliJ users never
         * noticed, because the sources jar is published too and the IDE reads the comments from
         * there; everyone else got nothing.
         *
         * The task name is Dokka 2's. `dokkaHtml` is a v1 task and the plugin now reports it as
         * disabled, which is the sort of thing that builds a jar with nothing in it and says
         * BUILD SUCCESSFUL, so it was read from `gradlew tasks`, not from a guide.
         */
        configure(
            KotlinJvm(
                javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"),
                sourcesJar = SourcesJar.Sources(),
            ),
        )
        coordinates(rootProject.group.toString(), project.name, rootProject.version.toString())
        pom { streamlordPom(project) }
    }
}

/** What Maven Central asks of every published module's POM. */
fun MavenPom.streamlordPom(project: Project) {
    name.set(project.name)
    // Every published module sets its own, so this only catches a new one that forgot.
    description.set(project.provider { project.description ?: "Streamlord: a Datastar toolchain for Kotlin." })
    url.set("https://github.com/MarkusAugust/streamlord")
    inceptionYear.set("2026")
    licenses {
        license {
            name.set("MIT")
            url.set("https://opensource.org/licenses/MIT")
            distribution.set("repo")
        }
    }
    developers {
        developer {
            id.set("MarkusAugust")
            name.set("Markus August")
            url.set("https://github.com/MarkusAugust")
        }
    }
    scm {
        url.set("https://github.com/MarkusAugust/streamlord")
        connection.set("scm:git:https://github.com/MarkusAugust/streamlord.git")
        developerConnection.set("scm:git:git@github.com:MarkusAugust/streamlord.git")
    }
}

/**
 * The fixtures under [dir], at the repository root, that a module's tests compare with, and the
 * task [update] that rewrites them by running the tests matching [tests] with
 * `streamlord.<update>` set. The tests find the directory in `streamlord.<property>`. Every other
 * test task reads it as an input, so a change to a fixture alone runs the tests again; the task
 * that rewrites it reads nothing it writes, so it is never up to date or taken from the cache.
 * The source sets named in [compiling] compile the Kotlin under `<dir>/kotlin` with their own.
 */
fun Project.fixtures(
    dir: String,
    property: String,
    update: String,
    tests: String,
    what: String,
    compiling: Set<String> = emptySet(),
) {
    val fixtures = rootProject.layout.projectDirectory.dir(dir)
    // Lazily, since a module creates some of its source sets after this runs.
    extensions.getByType<SourceSetContainer>().matching { it.name in compiling }.configureEach {
        (extensions.getByName("kotlin") as SourceDirectorySet).srcDir(fixtures.dir("kotlin"))
    }
    tasks.withType<Test>().configureEach { systemProperty("streamlord.$property", fixtures.asFile.path) }
    tasks.withType<Test>().matching { it.name != update }.configureEach {
        inputs.dir(fixtures).withPropertyName(property).withPathSensitivity(PathSensitivity.RELATIVE)
    }
    val test = extensions.getByType<SourceSetContainer>().getByName("test")
    tasks.register<Test>(update) {
        description = "Rewrites $what."
        group = "verification"
        testClassesDirs = test.output.classesDirs
        classpath = test.runtimeClasspath
        useJUnitPlatform()
        filter { includeTestsMatching(tests) }
        systemProperty("streamlord.$update", "true")
        doNotTrackState("rewrites $dir")
    }
}

// The approved wire transcripts under conformance/wire: what each adapter answers a fixed set of
// requests on each engine or stack, committed as text.
project(":streamlord-ktor") {
    fixtures(
        "conformance/wire",
        "wireDir",
        "updateTranscripts",
        "*WireTranscriptTest",
        "the wire transcripts under conformance/wire from what the Ktor adapter answers now",
        // The requests every adapter answers and the comparison with their transcripts, and where the tests serve.
        compiling = setOf("test", "oldestKtorTest", "javaxTomcatTest"),
    )
}
project(":streamlord-spring") {
    fixtures(
        "conformance/wire",
        "wireDir",
        "updateTranscripts",
        "*WireTranscriptTest",
        "the wire transcripts under conformance/wire from what the Spring adapter answers now",
        compiling = setOf("test"),
    )
}
project(":streamlord-kotlinx-html-datastar-pro") {
    fixtures(
        "conformance/dsl",
        "dslDir",
        "updateClientReadings",
        "*AsTheClientReadsItTest",
        "the inputs of the fixtures under conformance/dsl from what the DSL writes now",
    )
}
