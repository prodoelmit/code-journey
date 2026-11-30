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

The result is `{total_links, resolved, problems[]}`; each problem names the step, link and a status:
`ambiguous`, `fuzzy`, `unresolved` or `file_not_found`.

Links are located by the anchor: exact match, then ignoring whitespace differences, then approximate
match. The line hint only chooses between candidates. After a link is resolved it follows later edits.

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
