# ticket-page

Builds one static, bilingual (RU/EN) page pair (`index.html` = RU, `en/index.html` = EN) for a MuseScore ticket from a `story.json`:
the story, the journey steps with code, and the diff. python3 stdlib + git only, offline.

    python3 -I tools/ticket-page/ticket_page.py story.json --out DIR
    artifact-bundle --story story.json --no-upload      # page + evidence; drop --no-upload only after checking it
    python3 -I tools/ticket-page/test_ticket_page.py
    node tools/ticket-page/browser_check.mjs BUNDLE_DIR [--expect-pr N]   # headless shell, same CSP as the server
    node tools/ticket-page/browser_check.mjs --url https://artifacts.prodoelmit.me/b/<hash>/

Exit 2 = refused (bad story or privacy guard); nothing is written. Updating a page = a new bundle = a new URL.

## story.json

A superset of the IDE plugin's `show_journey` input; `show_journey(file=story.json)` shows the Russian
`title`/`text`. Extra keys are ignored by the plugin. See `fixtures/story.example.json`.

- `title`, `title_en`, `root`, `ticket {number,url,pr_url}`: `pr_url` is the public upstream PR
  `https://github.com/<public_repo>/pull/N` (anything else, e.g. the private wip PR, is refused). Without it the header shows the
  issue link and the note "PR is not open yet"; the builder does not refuse.
- `page`: `repo` (git dir, default `root`), `base` (sha the branch started from), `head` (branch tip),
  `public_base` (a commit on upstream musescore/MuseScore with the same files as `base`), `upstream_remote`, `public_repo`
- `story`: `[{title, title_en, text, text_en}]` markdown blocks with images
- `steps`: `text`, `text_en`, `title`+`title_en`, and `code`/`links`/`diffs`
  (`file` repo-relative, `anchor`, `line` hint, `end_anchor`, `lines_before`, `lines_after`, `label`, `label_en`)
- Markdown: paragraphs, `###`, lists, GFM tables (header, alignment row, marks in cells, `\|`), `**b**`, `*i*`, `` `code` ``, links, fenced blocks, images, citations
  `[t](code:N)` / `(diff:N)` / `(link:N)`. Raw HTML is escaped. Images: local file or `https://artifacts.prodoelmit.me/…`.

## What is shown

- An excerpt that touches no changed line: the BASE text, a folded whole base file, a GitHub link to those lines at `public_base`.
- An excerpt in the change: only the diff hunk(s) (never head text). Old-code link only when base == public blob.
- Defaults: `code`/`diffs` 9 lines after the anchor, `links` 3; at most 60 lines.
- Anchors match ignoring whitespace runs; a single-line anchor may be part of a line.

## Privacy guard (refuses, before any upload)

changed code only as hunks (head blobs are read only to locate anchors); no `MuseScore-wip` / `github.com/prodoelmit`
and no github link outside `<public_repo>/(blob|issues|pull|commit)/`; no home/slot paths (`/Users/`, `/home/`, `.treehouse`,
`_worktrees`, `~/M/`, the real home) in prose; the real home and slot paths in the page; `public_base` must exist locally and be
reachable from a ref of a remote whose URL is github.com/musescore/musescore (not `fork`, not `private`), and every file shown
from base must have the same blob at `base` and `public_base`; only local or artifacts.prodoelmit.me images. No fetch, no network.
Fenced code in prose is not checked against the diff.

## Language switch (no scripts)

artifacts.prodoelmit.me answers every bundle with `Content-Security-Policy: sandbox allow-downloads allow-popups
allow-popups-to-escape-sandbox` - no `allow-scripts`, so inline JS never runs and a static file server ignores `?lang=en`.
That is why a script-based `?lang=en` could not work. The bundle therefore holds two plain pages: `/` (RU) and `/en/` (EN);
the sticky header carries the PR link, the issue link and the RU/EN toggle as ordinary links. `?lang=en` is NOT supported.
`browser_check.mjs` drives real Chrome over CDP against a local server that sends the same CSP (or against a published URL).

## Browser check: chrome-headless-shell only

`browser_check.mjs` and the python `Browser` test never start `/Applications/Google Chrome.app` (a running Chrome stops the
human's own Chrome from opening windows). They use a separate chrome-headless-shell:

    npx @puppeteer/browsers install chrome-headless-shell@stable --path ~/.cache/ticket-page   # ~220 MB, once

Looked up as `$CHROME_HEADLESS_SHELL`, else the newest `~/.cache/ticket-page/chrome-headless-shell/*/*/chrome-headless-shell`.
Missing: the check prints `SKIP ...` and exits 0, the python test is skipped; there is no fallback to Chrome.app.

The shell always dies with the check: own process group, killed on success, failed check, exception, SIGINT/SIGTERM/SIGHUP;
a detached `sh` watchdog reaps the group and the temp profile (`$TMPDIR/tp-chrome-*`) when node is SIGKILLed;
`TP_WATCH_PARENT=1` also exits when the starting process (e.g. the python test) is killed. Proof:
`python3 -I tools/ticket-page/test_cleanup.py` (private TMPDIR per scenario; `TP_TEST_FAULT=fail|exception|hold` are its hooks).
