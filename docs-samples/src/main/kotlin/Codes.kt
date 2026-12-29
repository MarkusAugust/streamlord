@file:OptIn(InternalStreamlordApi::class)

import no.sobernetics.streamlord.analysis.IssueCode
import no.sobernetics.streamlord.analysis.topicOf
import no.sobernetics.streamlord.core.InternalStreamlordApi
import no.sobernetics.streamlord.core.json.JsonWriter
import java.io.File
import kotlin.system.exitProcess

/*
 * The codes of the analysis as the site lists them, in docs/src/generated/codes.json: each code, in the order the analysis
 * declares them, with the inspection `@Suppress` names it by. The rules for coding agents, /rules.txt, list them from that file,
 * so the list is the analysis's own and never typed. Locally a stale file is written anew; in CI it fails the build.
 */

/** The codes in an array, laid out as the site's formatter keeps them. */
fun codesJson(): String =
    IssueCode.entries.joinToString(",\n", "[\n", "\n]\n") { code ->
        val id = JsonWriter.writeString(code.id)
        val inspection = JsonWriter.writeString(topicOf(code).inspection)
        "  {\n    \"code\": $id,\n    \"inspection\": $inspection\n  }"
    }

/** `<codes.json> write|fail`. */
fun main(args: Array<String>) {
    val file = File(args[0])
    val wanted = codesJson()
    if (file.isFile && file.readText() == wanted) return println("The codes on the site are the analysis's.")
    if (args[1] == "fail") {
        System.err.println("${file.name} is stale. Run ./gradlew :docs-samples:checkDocSamples locally and commit what it rewrites.")
        exitProcess(1)
    }
    file.apply { parentFile.mkdirs() }.writeText(wanted)
    println("Rewrote ${file.name} from the analysis. Commit the change.")
}
