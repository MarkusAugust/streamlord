/**
 * `rules.txt`: the rules alone, for a coding agent that writes Datastar in Kotlin, beside
 * `llms.txt`, which is the index of every page. The rules are written here; the list of codes
 * is not. It is the analysis's own, from `generated/codes.json`, which docs-samples writes from
 * `IssueCode` and CI holds to it, each with the first sentence of its entry on the page of
 * editor messages, which a test holds to the same codes. So the list cannot drift from the check.
 */

/** A code as `generated/codes.json` lists it. */
export type Code = { code: string; inspection: string }

const RULES = `## The dollar trap

In a plain Kotlin string Kotlin fills in \`$count\` itself, so the browser gets \`3++\` and never sees the signal. It compiles, and the page does nothing. Write a signal one of three ways:

\`\`\`kotlin
button { dataOnClick(increment("count")) }   // a helper writes the expression
button { dataOnClick($$"$count++") }         // Kotlin 2.2+: in $$"..." a single $ is a dollar
button { dataOnClick("\${'$'}count++") }      // any Kotlin
\`\`\`

A helper that takes a signal's name takes it without the dollar: \`dataBind("query")\`, not \`dataBind("$query")\`.

## How a value is marked

The check judges a Kotlin value written into an expression or a script by its type. A number or a boolean is safe there, and so are your own words: a constant, a literal, the \`name\` of an enum value, or a \`val\` set to such words and numbers. Any other \`String\` is a value from outside, wherever it came from.

A function, a property or a parameter of your own whose \`String\` is a Datastar expression is marked with \`@DatastarExpression\`:

\`\`\`kotlin
import no.sobernetics.streamlord.html.DatastarExpression

@DatastarExpression
fun load(page: Int): String = statements(set("page", page), get("/heroes"))

fun FlowContent.runOnce(@DatastarExpression expression: String) {
    div { dataInit(expression) }
}
\`\`\`

Then \`dataOnClick(load(2))\` is no \`value-as-expression\`, and what \`load\` returns and \`runOnce\` is given is judged instead. Never mark a value from outside: the mark says that the text is code.

## Where a value from outside must never stand

Escaping cannot save a value where the browser runs it:

- in a Datastar expression, as in \`dataOnClick("@get('/heroes/$name')")\`, where a \`'\` in it ends the string and the rest runs;
- inside a JavaScript string in a template, \`data-text="'{{ name }}'"\`;
- in a script sent with \`executeScript\`, an event handler such as \`onClick\`, a \`<script>\`, \`style\`, or a link that starts with \`javascript:\`;
- in \`unsafe { }\`, and as a signal's name.

Put it in a \`data-*\` attribute of its own, where it is escaped, and read it from there:

\`\`\`kotlin
button {
    attributes["data-name"] = name
    dataOnClick($$"$hero = el.dataset.name")
}
\`\`\`

In a template write \`data-value="{{ name }}"\` and read \`el.dataset.value\`. In a script, write \`JsonWriter.writeString(name)\` outside the script's own quotes. Text in the DSL, \`p { +name }\`, and an ordinary attribute are escaped, and safe.

## What throws

The SDK throws where the mistake is made, as the page renders or the event is built:

- an attribute helper given no expression, \`dataShow("")\`, as an emptied \`$\` trap leaves it;
- a signal name with a hyphen, \`dataSignals("first-name" to "")\`, and a capital in an attribute name, \`dataAttr("strokeWidth", "2")\`;
- a patch mode that adds to another element, such as \`ElementPatchMode.APPEND\`, without a selector, and a selector that is blank or holds a line break;
- \`patchSignals\` of anything but one JSON object, and a blank script;
- with \`Streamlord(guardElements = true)\`, HTML patched as a string with an empty expression, a misspelt attribute, or no selector and no \`id\`.

## The check that fails a build

With Gradle, \`plugins { id("no.sobernetics.streamlord") }\` at the release the BOM names, and \`./gradlew check\`. With Maven, the plugin \`no.sobernetics.streamlord:streamlord-check\` with the goal \`check\`, and \`mvn verify\`. It knows the type of every value, and fails on each error and on each \`unsafe-interpolation\` or \`value-as-expression\` warning, one line each:

\`\`\`text
src/main/kotlin/Page.kt:12:40: error: ... [kotlin-interpolation]
\`\`\`

Every finding, with its fixes as edits, is in \`build/reports/streamlord/main.jsonl\` (Maven: \`target/streamlord/main.jsonl\`), one JSON object to a line. \`./gradlew streamlordCheck --fix\` (Maven: \`mvn verify -Dstreamlord.fix\`) makes each fix that is the one right answer and prints the others, which are yours to choose. \`./gradlew -q streamlordExplain --code <code>\` (Maven: \`mvn -q streamlord:explain -Dstreamlord.code=<code>\`) prints a code's rule with a wrong and a right form.

Without a plugin, one test reads the text alone, with \`streamlord-analysis\` among the test dependencies:

\`\`\`kotlin
@Test
fun \`markup holds\`() = Analyzer().checkProject()
\`\`\`

Mark a helper that gives an expression rather than silence it. Silence one place you know is right with \`@Suppress\` and the inspection the list below names for its code. Match a finding on its code, never on its message.`

/** The first sentence of the entry for [code] on the page of editor messages. */
function summary(messages: string, code: string): string {
  const lines = messages.split("\n")
  const at = lines.indexOf(`### \`${code}\``)
  if (at < 0) throw new Error(`messages.md has no entry for ${code}`)
  const paragraph: string[] = []
  for (const line of lines.slice(at + 1)) {
    if (line.trim() === "") {
      if (paragraph.length > 0) break
      continue
    }
    if (line.startsWith("#")) break
    paragraph.push(line.trim())
  }
  const text = paragraph.join(" ")
  const end = text.search(/\.(\s|$)/)
  return end < 0 ? text : text.slice(0, end + 1)
}

/** The whole file: what it is, the rules, and every code with what it means, its entry and its inspection. */
export function rulesTxt(site: URL, codes: Code[], messages: string): string {
  const page = (path: string) => new URL(path, site).href
  const listed = codes.map(
    ({ code, inspection }) =>
      `- \`${code}\` (${inspection}): ${summary(messages, code)} ${page(`/messages/#${code}`)}`,
  )
  return `# Streamlord: the rules

> The rules a coding agent needs to write Datastar in Kotlin with Streamlord, and the check that holds the code to them.

Why each rule holds: ${page("/values/")}
Every page of the documentation: ${page("/llms.txt")}

${RULES.replace(/\]\((\/[^)\s]*)\)/g, (_, path: string) => `](${page(path)})`)}

## The codes

Each finding carries one of these. The check writes them as \`[code]\`, and each links to its entry.

${listed.join("\n")}
`
}
