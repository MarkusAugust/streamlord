package no.sobernetics.streamlord.check

import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoFailureException

/**
 * The goal `explain` of this jar as a Maven plugin: prints what the code `-Dstreamlord.code` names means, with a wrong and a right
 * form, as `explain <code>` of the program does. It needs no project and starts no process: the entries are in this jar.
 */
internal class ExplainMojo : AbstractMojo() {
    private var code: String? = null

    override fun execute() {
        val (said, known) = explain(code?.takeIf { it.isNotBlank() })
        if (!known) throw MojoFailureException(said.removePrefix("streamlord-check: "))
        // To the console as it is, so that -q leaves it in, and without a level before each line.
        print(said)
        System.out.flush()
    }
}
