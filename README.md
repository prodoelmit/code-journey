# Code Journey

A JetBrains IDE plugin that lets an agent show a code walkthrough in the IDE. It adds the tools
`show_journey`, `list_journeys`, `reopen_journey`, `get_questions`, `answer_question` and `subscribe_questions` to the IDE's bundled
MCP server and renders journeys in the **Code Journey** tool window.

Targets build 263 (CLion and other IDEs with the `com.intellij.mcpServer` plugin).

## Questions

Select text in a journey (prose, a code excerpt, an inline diff, an earlier answer) and choose *Ask About
Selection* from the context menu, or press `Ctrl+Alt+Shift+/` (`⌘⌥⇧/` with the macOS keymap). Enter sends,
Shift+Enter breaks the line. The popup's drop-down chooses what it is: **Ask** (the agent only explains) or
**Request** (an action you ask for, such as "mark a TODO"; the agent may do it within its normal permissions and
reports back in the answer).

**Threads.** A question opens a message thread in a popup at the place asked about. The journey text itself is not
changed: the selected text is marked (amber while waiting, in the link colour once answered) and a line under the step
names each thread; a click on either reopens the popup, and Escape or a click outside closes it (unsent text is
kept; a message being sent is not offered again, and comes back as unsent only if sending fails). Type to reply; to quote, select text of a message and choose
*Reply with Quote* (same menu and shortcut). A reply is a follow-up with `parent_id` and `thread_id` (the thread's
first question). *Copy as prompt* puts a message and its thread on the clipboard for an agent that is not listening.

**Questions about the project.** The field at the top of the *Questions* tab asks a question tied to no code and
no journey: type and press Enter. *New Code Journey Question* (`Ctrl+Alt+Shift+K`, `⌘⌥⇧K` with the macOS keymap;
also in the *Tools* menu) opens the tab with the cursor in that field. It becomes an ordinary thread.

**Proposals.** An agent that wants a go-ahead for a change answers with `proposal=true`: all diffs of the answer are
shown inline with one **Approve** button under them, in the thread popup. Asking for changes is a
reply. A click adds an approval message to the thread, which the agent gets like any other with `approves` set; the
IDE writes no files. A newer proposal in the same thread replaces the older one.

The same action is in the **code editor's** context menu, with the same shortcut: it asks about the selected
text, else the caret line. Such a question belongs to no journey; its thread opens in the same popup and an icon
in the gutter reopens it.

Below the field, the *Questions* tab lists all threads, newest activity first, one line each: the first message,
cut off, and a mark for waiting, answered or a proposal to approve. A click or Enter on a row (Down moves from the
field to the list) opens the thread's popup, headed with links to its place or journey. If an editor thread's lines
lie in a link or excerpt of the journey shown when it was started, the heading says which journey and step.

Questions are saved with the history, in `<journey id>.questions.json` beside the journey, and are deleted
with it; editor questions are in `editor.questions.json` (the newest 200; whole threads are dropped, answered
ones first). Exported files do not contain them.

- `get_questions(journey_id?, status?, claim?, owner?)` → `{questions: […], question_feed, watch, owner}`
  across **all open projects**, from any working directory (no `projectPath`); `status` is `pending`
  (default), `answered` or `all`. A question has `id, kind, project_path, claimed_by, claim_expires_at, status,
  question, asked_at, journey_id, journey_title, root, step, step_title, step_text, selection_kind,
  selected_text, file, start_line, end_line, anchor, language, diff, side, in_reply_to, touches_journey_id,
  touches_step, answer, answer_journey_id, parent_id, thread_id, intent, parent_question, parent_answer, quote,
  place, thread, approves`; what does not apply is null. `approves` is `{question_id, diffs}` when the message is a
  click on Approve. `quote` is what a reply quotes, `place` the selection the thread is
  about, `thread` all its messages. `kind` is `journey`, `editor` or `project`; a
  `project` question has no journey, file or selected text; an
  editor question has `journey_id`, `journey_title` and `step` null and `file` relative to `project_path`. The
  agent passes `project_path` as `projectPath` to the IDE's other tools when reading code. The IDE's MCP server
  resolves a project before **every** tool call, so `get_questions`, `answer_question` and `subscribe_questions`
  still need a `projectPath` (any open project's; their value is ignored).
- **Claims.** `claim=true` (pending only) atomically hands each pending question nobody holds to the caller
  and returns just those, plus the ones the caller holds already (renewed). A claim is held in the IDE's
  memory for 10 minutes and lapses if the question is not answered; answering releases it. `owner` is the
  caller's session id; without it one is made up and returned as `owner`. Several sessions following the feed
  therefore answer each question once.
- **Subscriptions.** `subscribe_questions(owner, projects)` replaces the list of projects a session follows (empty:
  all again). A project is the **exact** path of an open IDE project, compared after `~`, `..` and symbolic links
  are resolved; no prefix matching and no repository/worktree identity, since several checkouts of one repository
  can have different agents. The IDE stores it as `~/.code-journey/subscriptions/<owner>.json`, plus
  `<owner>.patterns` (one `"project":"<path>"` per line) for the shell monitor. The monitor prints only matching
  lines, and `get_questions(claim=true, owner)` claims only these projects. No file means every project.
- `show_journey(…, owner?)`: questions about that journey are offered to `owner` for 20 seconds before any
  other session can claim them.
- `answer_question(id, markdown, links?, code?, diffs?, proposal?)` shows the answer, written like a step, under the
  question → `{question_id, journey_id, step, report}`. A question is answered once.
- `show_journey(…, reply_to=id)` answers with a whole new journey; each of the two links to the other.

### Question feed

Each new question of any project appends one line to the one global file `~/.code-journey/questions.jsonl`.
The results of `show_journey`, `reopen_journey`, `list_journeys` and `get_questions` name it as `question_feed`.

```json
{"v":3,"question_id":"q-…","project":"/Users/me/M/MuseScore","kind":"journey","journey_id":"j-…","step":2,"asked_at":"2026-12-01T10:15:30.123Z","parent_id":null,"thread_id":null,"intent":"ask"}
```

Lines hold ids, the project's path (normalised) and the thread and intent only. The file (mode 0600) is appended to until it would exceed 64 KB,
then atomically replaced by a new file holding just the new line, which `tail -F` picks up. A system property
`codejourney.feed.dir` moves the directory. (0.5 had one feed per project under `~/.code-journey/feed/`;
it is gone.)

`show_journey`, `list_journeys` and `get_questions` also return a `watch` instruction: the Monitor command
that follows the feed, for any agent that can run one.

### Claude Code plugin

This repo is a Claude Code marketplace. The plugin in [`claude-plugin/`](claude-plugin) follows the global feed
from session start to its end (a plugin monitor, interactive sessions only), whatever the working directory,
and carries the [skill](claude-plugin/skills/code-journey/SKILL.md) that tells Claude how to answer. Start
Claude Code anywhere: the questions of all projects arrive, and `get_questions(claim=true)` gives each to one
session only. After updating, check that the plugin shows version 0.12.0 (the version is bumped with every change,
or Claude Code keeps the cached copy):

```sh
claude plugin marketplace add prodoelmit/code-journey
claude plugin install code-journey@code-journey
```

The monitor (`monitors/follow-feed.sh`) is a `tail -n0 -F` of the global file and waits for it if it is not
there yet. Claude Code documents `${CLAUDE_SESSION_ID}` for skill text only: a plugin monitor `command` resolves just
`${CLAUDE_PLUGIN_ROOT}`, `${CLAUDE_PLUGIN_DATA}` and `${CLAUDE_PROJECT_DIR}`, and exports nothing. So the monitor
makes up an id (or takes `$CODE_JOURNEY_OWNER`) and prints it as its first line; the agent subscribes and claims
under that id, and the monitor reads `subscriptions/<id>.patterns` on every line, so a change applies at once.
Other agents: copy the skill, and use the `watch` hint.

## History

The input of every `show_journey` call is saved with its title and time, and the last 30 are kept per
project. The tool window restores the journey shown last when the project is opened again, and its picker
switches between the saved ones. The buttons next to it delete the shown entry, export it as a `.json` file
and import such a file (a bare `{title, steps, root?}` object works too) as a new entry.

A restored or reopened journey is built anew: anchors are located in the current code, excerpts, images and
git revisions are read again, and what no longer resolves is marked like in a new call.

The history is one JSON file per journey in `projects/<project>/code-journey/` under the IDE's system
directory (on macOS `~/Library/Caches/JetBrains/<IDE version>/`), outside the project. That directory
belongs to one IDE version and one project path: export what should outlive either.

- `list_journeys()` → `{journeys: [{id, title, shown_at, steps, last_shown}], question_feed}`, newest first
- `reopen_journey(id)` shows a saved journey and returns what `show_journey` returns

## Showing a journey

`show_journey(title, steps, root?, reply_to?)`

- `steps[]`: `text` (markdown), optional `title`, `links[]`, `code[]`, `diffs[]`
- `links[]`: `file` (absolute, or relative to `root` / the project directory), `anchor` (snippet copied
  from the file), optional `line` (1-based hint), optional `label`
- `code[]`: `file`, `anchor`, optional `line`, `end_anchor`, `lines_before`, `lines_after`, `label`
- `diffs[]`: `file`, then either `before_text` and `after_text`, or `base_ref` with optional `head_ref`
  (default: the working tree); optional `anchor`, `line`, `label`, `inline`
- prose can cite a link or diff of its step as `[text](link:N)` or `[text](diff:N)`, `N` starting at 1

The page shows each step's prose, code excerpts, inline diffs, then the lists of links and diffs.

The result is `{journey_id, question_feed, total_links, resolved, links[], problems[], bad_references[],
code[], block_problems[]}`:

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

### From a file

Instead of `title` and `steps`, `show_journey(file="path/to/story.json")` reads them (and `root`) from a JSON file;
`~/` and project-relative paths work, a relative `root` in the file starts at the file's directory and an explicit
`root` argument wins. The file may carry more keys, they are ignored: `story.json` of a ticket page adds
`title_en`, `text_en`, `story` and `page` for `tools/ticket-page` (see its README); the IDE shows the Russian `text`/`title`.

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

- The history keeps 30 journeys per project; an imported file is at most 20 MB.
- Files over 5 MB are not searched; anchors are cut to 500 characters. Diff sides are at most 1 MB.
- Mermaid, base64 and remote images are not supported.
- The approximate search has a cost limit per link. In large repetitive files it covers the lines
  nearest to the hint first and says if it stopped early.

## License

[MIT](LICENSE)
