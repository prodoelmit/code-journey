# Code Journey

A JetBrains IDE plugin that lets an agent show a code walkthrough in the IDE. It adds one tool,
`show_journey`, to the IDE's bundled MCP server and renders the result in the **Code Journey** tool window.

Targets build 263 (CLion and other IDEs with the `com.intellij.mcpServer` plugin).

## Tool

`show_journey(title, steps, root?)`

- `steps[]`: `text` (markdown), optional `title`, `links[]`
- `links[]`: `file` (absolute, or relative to `root` / the project directory), `anchor` (snippet copied
  from the file), optional `line` (1-based hint), optional `label`
- prose can cite a link of its step as `[text](link:N)`, `N` starting at 1

The result is `{total_links, resolved, links[], problems[], bad_references[]}`:

- `links[]`: every link as `{step, link, file, status, line}`. The status is `ok`, `ambiguous`, `fuzzy`,
  `unresolved` or `file_not_found`; `line` is where the link opens. For `unresolved` it is only the line
  hint kept within the file (1 without a hint); it is null if the file was not found or not searched.
- `problems[]`: the links that are not `ok`, with their `anchor` and a `message`
- `bad_references[]`: `{step, reference, message}` for each `link:N` in prose that points at no link

Links are located by the anchor: exact match, then ignoring whitespace differences, then inside longer
identifiers, then approximate match (wrapped lines and extra lines between the anchor's lines are
tolerated). The latter two are reported as `fuzzy`. The line hint only chooses between candidates; if
there are several and the hint is more than 20 lines off, or equally close to two, the link is
`ambiguous`. After a link is resolved it follows later edits.

The tool window marks links that are not `ok` and dead citations, explains them on hover, and shows a
warning when one is clicked.

## Build

Needs Java 25 (the JBR of the target IDE works). The IDE to compile against is `idePath` in
`gradle.properties`.

```sh
JAVA_HOME=~/Applications/CLion.app/Contents/jbr/Contents/Home ./gradlew test buildPlugin
```

Install `build/distributions/code-journey-*.zip` with *Settings | Plugins | Install Plugin from Disk*,
confirm with *Apply* (restart if asked), and enable the MCP server in *Settings | Tools | MCP Server*.

## Limits

- Only the last journey of a project is kept, until the project is closed.
- Files over 5 MB are not searched; anchors are cut to 500 characters.
- The approximate search has a cost limit per link. In large repetitive files it covers the lines
  nearest to the hint first and says if it stopped early.
