import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    // Publishes to the Gradle Plugin Portal, and nowhere else: `./gradlew -p gradle-plugin publishPlugins`.
    alias(libs.plugins.gradle.plugin.publish)
}

group = "io.github.markusaugust.streamlord"
version =
    providers
        .fileContents(layout.projectDirectory.file("../gradle.properties"))
        .asText
        .get()
        .lines()
        .first { it.startsWith("version=") }
        .substringAfter('=')

kotlin {
    explicitApi()
    jvmToolchain(21)
    // The level the published modules are built to. The plugin runs on the standard library
    // Gradle embeds, gradleOldestKotlin on gradleOldest in the catalog, so it may call only what
    // that has; OldestGradleKotlinTest holds it to that.
    coreLibrariesVersion = libs.versions.kotlinFloor.get()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        val floor =
            KotlinVersion.fromVersion(
                libs.versions.kotlinFloor
                    .get()
                    .substringBeforeLast('.'),
            )
        languageVersion.set(floor)
        apiVersion.set(floor)
        allWarningsAsErrors.set(true)
        freeCompilerArgs.addAll("-Xjdk-release=17", "-Xjsr305=strict")
    }
}

java {
    targetCompatibility = JavaVersion.VERSION_17
}

gradlePlugin {
    website.set("https://streamlord.sobernetics.no")
    vcsUrl.set("https://github.com/MarkusAugust/streamlord")
    plugins {
        create("streamlord") {
            id = "io.github.markusaugust.streamlord"
            implementationClass = "io.github.markusaugust.streamlord.gradle.StreamlordPlugin"
            displayName = "Streamlord"
            description = "Checks the Datastar attributes of the kotlinx.html DSL, HTML and templates as part of the build, with the type of every value."
            tags.set(listOf("kotlin", "datastar", "html", "security", "static-analysis"))
        }
    }
}

// The check the plugin starts is the one of its own version.
val writeVersion =
    tasks.register<WriteProperties>("writeVersion") {
        property("version", project.version.toString())
        destinationFile.set(layout.buildDirectory.file("version/io/github/markusaugust/streamlord/gradle/version.properties"))
    }

sourceSets.main {
    resources.srcDir(files(layout.buildDirectory.dir("version")).builtBy(writeVersion))
}

tasks.withType<Jar>().configureEach {
    from(layout.projectDirectory.file("../LICENSE")) { into("META-INF") }
}
