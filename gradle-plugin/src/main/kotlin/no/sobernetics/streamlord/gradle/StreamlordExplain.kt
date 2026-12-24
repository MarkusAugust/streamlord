package no.sobernetics.streamlord.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations
import javax.inject.Inject

/** Prints what a code of the check means, with a wrong and a right form: `streamlordExplain --code kotlin-interpolation`. */
@UntrackedTask(because = "it prints, and makes nothing")
internal abstract class StreamlordExplain
    @Inject
    constructor(
        private val processes: ExecOperations,
    ) : DefaultTask() {
        /** The program's jars, whose own copy of the page of editor messages is what is printed. */
        @get:Classpath
        abstract val program: ConfigurableFileCollection

        /** The code to explain. */
        @get:Input
        @get:Optional
        @get:Option(option = "code", description = "The code to explain, such as kotlin-interpolation.")
        abstract val code: Property<String>

        @TaskAction
        fun explain() {
            val exit =
                processes
                    .javaexec {
                        it.classpath(program)
                        it.mainClass.set("no.sobernetics.streamlord.check.Check")
                        it.args(listOfNotNull("explain", code.orNull))
                        it.isIgnoreExitValue = true
                    }.exitValue
            if (exit !=
                0
            ) {
                throw GradleException(
                    "Name a code the check gives, as in streamlordExplain --code kotlin-interpolation. The codes are listed above.",
                )
            }
        }
    }
