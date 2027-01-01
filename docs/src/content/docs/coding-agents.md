---
title: "Coding agents"
description: "The rules in one file for a coding agent, the check's findings as JSON, and a hook that runs the check as the agent writes."
---

A coding agent makes the same mistakes as a person, faster, and telling it the rules is advice it may
not follow. Give it the rules, and run [the check](/editors/#check-the-same-in-ci) as it writes:

- [`rules.txt`](/rules.txt) holds the rules alone: the `$` trap, which values are yours, how to mark an
  expression of your own, where a value from outside must never stand, what throws, and the check, with every code it gives.
- The check writes each finding as JSON too, with its fixes as edits.
- A hook runs the check after each edit, and once more before the agent says it is done.

The gate is still the build in CI, which runs whatever the agent chose.

## The hook

In Claude Code, put this in `.claude/settings.json` in your project:

```json tab="Gradle" group=install label="Build tool"
{
  "hooks": {
    "PostToolUse": [
      {
        "matcher": "Edit|Write",
        "hooks": [
          {
            "type": "command",
            "command": "cd \"$CLAUDE_PROJECT_DIR\" && ./gradlew -q streamlordCheck >&2 || exit 2"
          }
        ]
      }
    ],
    "Stop": [
      {
        "hooks": [
          {
            "type": "command",
            "command": "grep -q '\"stop_hook_active\": *true' && exit 0; cd \"$CLAUDE_PROJECT_DIR\" && ./gradlew -q streamlordCheck >&2 || exit 2"
          }
        ]
      }
    ]
  }
}
```

```json tab="Maven" group=install
{
  "hooks": {
    "PostToolUse": [
      {
        "matcher": "Edit|Write",
        "hooks": [
          {
            "type": "command",
            "command": "cd \"$CLAUDE_PROJECT_DIR\" && mvn -q compile streamlord:check >&2 || exit 2"
          }
        ]
      }
    ],
    "Stop": [
      {
        "hooks": [
          {
            "type": "command",
            "command": "grep -q '\"stop_hook_active\": *true' && exit 0; cd \"$CLAUDE_PROJECT_DIR\" && mvn -q compile streamlord:check >&2 || exit 2"
          }
        ]
      }
    ]
  }
}
```

Where the check passes, the hook says nothing. Where it fails, the agent is given what the build
printed, each finding on its line and the build's failure, and goes on from there:

```text
1 finding
src/main/kotlin/Page.kt:8:27: error: Kotlin fills in $count here, so the browser never gets the signal. Write increment("count") instead of the string. ... [kotlin-interpolation]

FAILURE: Build failed with an exception.
...
```

Before it stops, the check runs once more and the agent is told what is still wrong. Asked to stop a
second time, it may: this is feedback, not a gate, since the agent can edit its own settings. Any
other harness that runs a command after an edit can run the same check, and read the JSON below.

## Explain and fix

`./gradlew -q streamlordExplain --code kotlin-interpolation` prints what a code means, with a wrong and
a right form, as its entry in [Editor messages](/messages/) has it. With Maven:
`mvn -q streamlord:explain -Dstreamlord.code=kotlin-interpolation`. A name that is no code fails, and
lists the codes.

`./gradlew streamlordCheck --fix`, or `mvn verify -Dstreamlord.fix` with Maven, makes each fix that is the one
right answer, such as taking out the space in `@get ('/rides')`, and prints the rest under their
findings:

```text
src/main/kotlin/Page.kt:7:27: fixed: Remove the space [action-space]
1 finding
src/main/kotlin/Page.kt:8:27: error: Kotlin fills in $count here, so the browser never gets the signal. Write increment("count") instead of the string. ... [kotlin-interpolation]
  fix, yours to choose: Use increment("count")
  fix, yours to choose: Make it a $$ literal, where $count is a signal
  fix, yours to choose: Escape as \$count
```

A fix that is a choice, such as which helper to write or moving a value into a `data-*` attribute, is
never made. The build fails on what is left, and the next build checks the code as the fixes left it.

## Findings as JSON

Beside the text report, the check writes every finding to `main.jsonl` in the same folder,
`build/reports/streamlord/` with Gradle and `target/streamlord/` with Maven: one JSON object to a line,
in the order of the text report, and an empty file where there is none. One object, on one line:

```json
{"code":"action-space","severity":"error","fails":true,"file":"src/main/kotlin/Page.kt","line":7,"column":27,"endLine":7,"endColumn":32,"message":"Datastar reads an action only as @get( with nothing before the parenthesis. With a space the @ reaches the browser, which cannot parse it.","link":"https://streamlord.sobernetics.no/messages/#action-space","fixed":false,"fixes":[{"title":"Remove the space","certain":true,"edits":[{"line":7,"column":31,"endLine":7,"endColumn":32,"text":""}]}]}
```

| Field | What it holds |
|---|---|
| `code` | the code, as in brackets on the text line |
| `severity` | `error`, `warning`, `info` or `hint` |
| `fails` | whether the finding fails the build |
| `file` | the path from where the build runs, with `/` |
| `line`, `column` | where the finding starts, both from 1 |
| `endLine`, `endColumn` | where it ends: the character after its last |
| `message` | the message, as on the text line |
| `link` | its entry in [Editor messages](/messages/) |
| `fixed` | whether `--fix` made its fix in this run |
| `fixes` | its quick fixes, each with a `title`, `certain` and `edits` |

`certain` is true for the one fix `--fix` makes; every other fix is a choice. Each edit replaces the
text from `line` and `column` up to `endLine` and `endColumn` with `text`, counted in the file as it was
read, before any edit. A column counts UTF-16 characters, and `\r\n` ends a line as `\n` does. Make all
the edits of one fix or none of them. A later release may add a field, so read the fields you know and
pass over the rest.
