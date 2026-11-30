# Code Journey

A JetBrains IDE plugin that lets an agent show a code walkthrough in the IDE. It adds one tool,
`show_journey`, to the IDE's bundled MCP server and renders the result in the **Code Journey** tool window.

Targets build 263 (CLion and other IDEs with the `com.intellij.mcpServer` plugin).

## Tool

`show_journey(title, steps, root?)`

- `steps[]`: `text` (markdown), optional `title`, `links[]`, `code[]`, `diffs[]`
- `links[]`: `file` (absolute, or relative to `root` / the project directory), `anchor` (snippet copied
  from the file), optional `line` (1-based hint), optional `label`
- `code[]`: `file`, `anchor`, optional `line`, `end_anchor`, `lines_before`, `lines_after`, `label`
- `diffs[]`: `file`, then either `before_text` and `after_text`, or `base_ref` with optional `head_ref`
  (default: the working tree); optional `anchor`, `line`, `label`, `inline`
- prose can cite a link or diff of its step as `[text](link:N)` or `[text](diff:N)`, `N` starting at 1

The page shows each step's prose, code excerpts, inline diffs, then the lists of links and diffs.

The result is `{total_links, resolved, links[], problems[], bad_references[], code[], block_problems[]}`:

- `links[]`: every link as `{step, link, file, status, line}`. The status is `ok`, `ambiguous`, `fuzzy`,
  `unresolved` or `file_not_found`; `line` is where the link opens. For `unresolved` it is only the line
  hint kept within the file (1 without a hint); it is null if the file was not found or not searched.
- `problems[]`: the links that are not `ok`, with their `anchor` and a `message`
- `bad_references[]`: `{step, reference, message}` for each `link:N` or `diff:N` in prose that points at
  nothing
- `code[]`: every excerpt as `{step, block, file, status, first_line, last_line}`. The status is `ok`,
  `truncated`, `ambiguous`, `fuzzy`, `unresolved` or `file_not_found`
- `block_problems[]`: `{step, kind, index, target, status, message}`, `index` counting from 1 per step
  and kind (for fences: among the fences that name a language)

| kind | statuses |
|---|---|
| `code` | `truncated`, `ambiguous`, `fuzzy`, `unresolved`, `file_not_found`, `end_anchor_not_found` |
| `diff` | `invalid`, `unknown_ref`, `file_not_found`, `empty_diff`, `binary`, `too_big`, `git_failed`, `truncated`, `ambiguous`, `fuzzy`, `unresolved`, `unavailable` |
| `image` | `file_not_found`, `too_big`, `unsupported`, `remote`, `forbidden_scheme` |
| `fence` | `unknown_language`, `highlight_failed` |

## Blocks

- **Code excerpts** are read by the IDE and highlighted with the editor's lexer in the current colour
  scheme (no semantic highlighting). An excerpt runs from `lines_before` (0) lines above the anchor to
  the end of `end_anchor` plus `lines_after` (0), or, without `end_anchor`, to `lines_after` (9) lines
  below the anchor. At most 60 lines of 300 characters. Its header opens the file at the anchor.
- **Diffs** open in the IDE's diff viewer; `anchor` / `line` scroll its new side. `inline: true` also
  shows unified hunks (3 context lines, at most 80 lines). Git content is read when the journey is shown
  and needs `git` on the path; a file missing at a revision is `file_not_found`.
- **Images** are `![alt](path)`, relative to `root` or the project directory: local files up to 10 MB in
  a format the IDE decodes, or SVG, fitted to the width. Clicking opens the file. Remote images become
  links, other schemes are dropped.
- **Fenced blocks** with a language are highlighted if the IDE knows it; `diff` colours added and removed
  lines.

Excerpts, diffs and images are snapshots: later edits do not change the page.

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
- Files over 5 MB are not searched; anchors are cut to 500 characters. Diff sides are at most 1 MB.
- Mermaid, base64 and remote images are not supported.
- The approximate search has a cost limit per link. In large repetitive files it covers the lines
  nearest to the hint first and says if it stopped early.
