import no.sobernetics.streamlord.analysis.IssueCode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The site's list of codes, which /rules.txt is made from, is the analysis's own: every code, and none it does not give. */
class CodesTest {
    private val committed = File("../docs/src/generated/codes.json")

    @Test
    fun `the site lists every code of the analysis, in its order, with the inspection that silences it`() {
        assertEquals(codesJson(), if (committed.isFile) committed.readText() else "", "run ./gradlew :docs-samples:checkDocSamples")
        val listed = Regex(""""code": "([^"]+)"""").findAll(committed.readText()).map { it.groupValues[1] }.toList()
        assertEquals(IssueCode.entries.map { it.id }, listed)
        assertEquals(
            true,
            "\"code\": \"kotlin-interpolation\",\n    \"inspection\": \"KotlinInterpolationInspection\"" in committed.readText(),
        )
    }
}
