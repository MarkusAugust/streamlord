description = "Streamlord core: the Datastar protocol, pure and without allegiance to any framework."

dependencies {
    api(libs.kotlinx.coroutines.core)

    // @Language on the JSON and JavaScript parameters, for IntelliJ. compileOnly: it never
    // reaches a consumer from here, and kotlin-stdlib ships the same artifact anyway.
    compileOnly(libs.jetbrains.annotations)

    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
}

/*
 * A consumer on Spring Boot runs on Boot's pin of coroutines, 1.10.2, which is the compile-time
 * version the default test task covers; a build without Boot's dependency management resolves the
 * highest on its classpath, Ktor's among them. So the tests also run on the newest release.
 */
val coroutinesNewestVersion = libs.versions.coroutinesNewest.get()

val newestCoroutinesTestRuntimeClasspath: Configuration =
    configurations.create("newestCoroutinesTestRuntimeClasspath") {
        extendsFrom(configurations.testRuntimeClasspath.get())
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        }
        resolutionStrategy.eachDependency {
            val coroutines = requested.group == "org.jetbrains.kotlinx" && requested.name.startsWith("kotlinx-coroutines")
            if (coroutines) useVersion(coroutinesNewestVersion)
        }
    }

val testNewestCoroutines =
    tasks.register<Test>("testNewestCoroutines") {
        description = "Runs the tests against kotlinx-coroutines $coroutinesNewestVersion."
        group = "verification"
        testClassesDirs =
            sourceSets.test
                .get()
                .output.classesDirs
        classpath = sourceSets.test.get().output + sourceSets.main.get().output + newestCoroutinesTestRuntimeClasspath
        useJUnitPlatform()
        // The timing tests use no coroutines and `test` runs them. Here they would only be timed again,
        // beside the other test tasks of the build.
        filter {
            excludeTestsMatching("*TimingTest")
            excludeTestsMatching("*.GrowthTest")
            excludeTestsMatching("*.JsonLimitsTest.a number of a million digits is refused before anything reads it")
            excludeTestsMatching("*.JsonRobustnessTest.one mebibyte parses in linear time")
            excludeTestsMatching("*.ScriptAndSignalsContextTest.checking the keys takes time in proportion to the text")
        }
    }

tasks.check { dependsOn(testNewestCoroutines) }

// The tests read these by path, so a change there must rerun them and not be served from the cache.
// CatalogNamesTest reads the catalog itself, to hold the generated names to it.
tasks.withType<Test>().configureEach {
    val root = rootProject.layout.projectDirectory
    inputs.dir(root.dir("catalog")).withPropertyName("catalog").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(root.dir("conformance/client")).withPropertyName("clientFixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(root.dir("conformance/dom")).withPropertyName("domFixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(
            root.file("editors/vscode/test/fixtures/cases/reference-hyphens.json"),
            root.file("editors/vscode/test/fixtures/cases/request-urls.json"),
        ).withPropertyName("editorFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

/*
 * The names core reads from the catalog, written out as Kotlin when the module builds: the
 * attributes by what their value is, and the two prefixes; and from catalog/template-syntax.json
 * the template constructs the markup walk passes over in a tag. Literals, so a server neither
 * parses JSON nor needs a resource for them, and a native image needs no configuration. The
 * analysis reads the whole catalog itself; CatalogNamesTest holds these to the files.
 */
@CacheableTask
abstract class GenerateCatalogNames : DefaultTask() {
    /**
     * The catalogs in catalog/, of which there must be one. A file tree, not the file it holds:
     * the configuration cache keeps a file resolved while the build is configured, and after a
     * catalog is renamed would hand the task the old path, where a tree is listed again each run.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val catalogs: ConfigurableFileCollection

    /** catalog/template-syntax.json, the template engines' constructs. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val templateSyntax: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val file =
            catalogs.files.singleOrNull()
                ?: throw GradleException("catalog/ must hold one datastar-*.json, not ${catalogs.files.map { it.name }}")

        @Suppress("UNCHECKED_CAST")
        val json = groovy.json.JsonSlurper().parse(file) as Map<String, Any?>
        val version = json["version"] as String
        check(file.name == "datastar-$version.json") { "${file.name} says it is Datastar $version" }

        @Suppress("UNCHECKED_CAST")
        val attributes = (json["attributes"] as List<Map<String, Any?>>)
        val names = attributes.map { it["name"] as String }

        fun kind(kind: String) = attributes.filter { (it["valueKind"] ?: "none") == kind }.map { it["name"] as String }

        fun literal(value: String): String {
            check(value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }) { "unexpected catalog name $value" }
            return "\"$value\""
        }

        fun set(values: List<String>) = values.joinToString(",\n", "\n        setOf(\n", ",\n        )") { "            ${literal(it)}" }

        val text =
            """
            |// Generated from catalog/${file.name} by :streamlord-core:generateCatalogNames. Do not edit.
            |package no.sobernetics.streamlord.core.catalog
            |
            |import no.sobernetics.streamlord.core.InternalStreamlordApi
            |
            |/**
            | * The names in catalog/${file.name} that core reads, in the catalog's order. Only the two
            | * prefixes, which the analysis and the editors read, are public; the rest is internal, so
            | * that an IDE never offers to import a name such as `attributes` into an application.
            | */
            |@InternalStreamlordApi
            |public object CatalogNames {
            |    /** The Datastar version the catalog describes. */
            |    internal const val VERSION: String = ${literal(version)}
            |
            |    /** The prefix of the standard bundle. */
            |    public const val PREFIX: String = ${literal(json["prefix"] as String)}
            |
            |    /** The prefix of the aliased bundle. */
            |    public const val ALIASED_PREFIX: String = ${literal(json["aliasedPrefix"] as String)}
            |
            |    /** Every attribute, free and Pro. */
            |    internal val attributes: Set<String> =${set(names)}
            |
            |    /** The attributes whose value is an expression, `valueKind: "expression"`. */
            |    internal val expressionAttributes: Set<String> =${set(kind("expression"))}
            |
            |    /** The attributes whose value is a signal filter, `valueKind: "filter"`. */
            |    internal val filterAttributes: Set<String> =${set(kind("filter"))}
            |
            |    /** The attributes whose value is a signal path, `valueKind: "signal"`. */
            |    internal val signalAttributes: Set<String> =${set(kind("signal"))}
            |
            |    /** The attributes that take a key, `keyed: true`. */
            |    internal val keyedAttributes: Set<String> =${set(attributes.filter { it["keyed"] == true }.map { it["name"] as String })}
            |}
            |
            """.trimMargin()
        val out = output.get().asFile.resolve("no/sobernetics/streamlord/core/catalog/CatalogNames.kt")
        out.parentFile.mkdirs()
        out.writeText(text)

        val syntaxFile = templateSyntax.get().asFile

        @Suppress("UNCHECKED_CAST")
        val syntax = groovy.json.JsonSlurper().parse(syntaxFile) as Map<String, Any?>

        // A Kotlin string literal of any text: the escapes a construct's opener can need.
        fun string(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""

        @Suppress("UNCHECKED_CAST")
        val pairs =
            (syntax["pairs"] as List<List<String>>).joinToString(",\n", "\n        listOf(\n", ",\n        )") { (open, close) ->
                "            ${string(open)} to ${string(close)}"
            }

        @Suppress("UNCHECKED_CAST")
        val braces =
            (syntax["braces"] as List<String>).joinToString(
                ",\n",
                "\n        listOf(\n",
                ",\n        )",
            ) { "            ${string(it)}" }
        val syntaxText =
            """
            |// Generated from catalog/${syntaxFile.name} by :streamlord-core:generateCatalogNames. Do not edit.
            |package no.sobernetics.streamlord.core.catalog
            |
            |/** The template engines' constructs in catalog/${syntaxFile.name}, in its order. */
            |internal object CatalogTemplateSyntax {
            |    /** The constructs that end at a closer: each opener and its closer. */
            |    val pairs: List<Pair<String, String>> =$pairs
            |
            |    /** The constructs that open a brace and end at the brace that balances it. */
            |    val braces: List<String> =$braces
            |}
            |
            """.trimMargin()
        out.resolveSibling("CatalogTemplateSyntax.kt").writeText(syntaxText)
    }
}

val generateCatalogNames =
    tasks.register<GenerateCatalogNames>("generateCatalogNames") {
        // The one catalog there is; a second version beside it is a decision this build should not guess.
        catalogs.from(
            rootProject.layout.projectDirectory
                .dir("catalog")
                .asFileTree
                .matching { include("datastar-*.json") },
        )
        templateSyntax.set(rootProject.layout.projectDirectory.file("catalog/template-syntax.json"))
        output.set(layout.buildDirectory.dir("generated/catalogNames"))
    }

kotlin.sourceSets.main {
    kotlin.srcDir(generateCatalogNames)
}

// How the tests read the catalog, conformance/ and the editor fixtures on the JVM; the JavaScript
// build of the same tests, editors/vscode/analysis-js, brings its own. testCommon runs on both.
kotlin.sourceSets.test {
    kotlin.srcDir(layout.projectDirectory.dir("src/testJvm/kotlin"))
    kotlin.srcDir(layout.projectDirectory.dir("src/testCommon/kotlin"))
}
