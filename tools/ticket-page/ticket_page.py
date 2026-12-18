#!/usr/bin/env python3
"""Build a static, bilingual (RU/EN) ticket page from a story.json. python3 stdlib + git only, offline.

    ticket_page.py story.json --out DIR [--title TITLE]

Called by `artifact-bundle --story`. See README.md for the story.json format and the privacy guard.
Exit codes of the CLI: 0 ok, 2 refused (StoryError / PrivacyError).
"""

import argparse
import html
import json
import os
import re
import subprocess
import sys
from pathlib import Path

MAX_EXCERPT_LINES = 60
DEFAULT_LINES_AFTER = 9
LINK_LINES_AFTER = 3
MAX_HUNK_LINES = 400
MAX_FOLD_BYTES = 400 * 1024
MAX_PAGE_BYTES = 5 * 1024 * 1024
ARTIFACTS = "https://artifacts.prodoelmit.me/"
IMAGE_MAGIC = ((b"\x89PNG\r\n\x1a\n", ".png"), (b"\xff\xd8\xff", ".jpg"), (b"GIF8", ".gif"))
UPSTREAM_URL = re.compile(r"github\.com[:/]musescore/musescore(\.git)?/?$", re.I)


class StoryError(Exception):
    """The story or the repository cannot be turned into a page."""


class PrivacyError(Exception):
    """The page would reveal something that must not be published."""


# ---------------------------------------------------------------- git

def git(repo, *args, check=True):
    env = dict(os.environ, GIT_TERMINAL_PROMPT="0")
    result = subprocess.run(["git", "-C", str(repo), "-c", "core.quotepath=off", *args], capture_output=True, env=env)
    if check and result.returncode:
        raise StoryError("git %s failed: %s" % (" ".join(args[:2]), result.stderr.decode(errors="replace").strip()))
    return result


def rev(repo, name, what="commit"):
    result = git(repo, "rev-parse", "--verify", "--quiet", "%s^{%s}" % (name, what), check=False)
    return result.stdout.decode().strip() if result.returncode == 0 else None


def blob_id(repo, sha, path):
    result = git(repo, "rev-parse", "--verify", "--quiet", "%s:%s" % (sha, path), check=False)
    return result.stdout.decode().strip() if result.returncode == 0 else None


def read_lines(repo, sha, path):
    """Lines of a file at a commit; None if it is not there."""
    result = git(repo, "show", "%s:%s" % (sha, path), check=False)
    if result.returncode:
        return None
    text = result.stdout.decode("utf-8", errors="replace").replace("\r\n", "\n")
    lines = text.split("\n")
    if lines and lines[-1] == "":
        lines.pop()
    return lines


def parse_diff(text):
    """{path: {"status", "hunks": [{os, ol, ns, nl, lines: [(tag, text)]}]}}"""
    files, current, hunk = {}, None, None
    for line in text.split("\n"):
        if line.startswith("diff --git "):
            current, hunk = {"status": "modified", "hunks": [], "path": None}, None
            continue
        if current is None:
            continue
        if hunk is None:
            if line.startswith("new file mode"):
                current["status"] = "added"
            elif line.startswith("deleted file mode"):
                current["status"] = "deleted"
            elif line.startswith("--- ") and line[4:] != "/dev/null":
                current["path"] = line[6:] if line.startswith("--- a/") else line[4:]
            elif line.startswith("+++ ") and line[4:] != "/dev/null":
                current["path"] = line[6:] if line.startswith("+++ b/") else line[4:]
            elif line.startswith("Binary files"):
                current["status"] = "binary"
        m = re.match(r"@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@", line)
        if m:
            hunk = {"os": int(m[1]), "ol": int(m[2] or 1) if m[2] != "0" else 0,
                    "ns": int(m[3]), "nl": int(m[4] or 1) if m[4] != "0" else 0, "lines": []}
            current["hunks"].append(hunk)
            if current["path"]:
                files[current["path"]] = current
            continue
        if hunk is not None and line[:1] in ("+", "-", " "):
            hunk["lines"].append((line[0], line[1:]))
        elif hunk is not None and line.startswith("\\"):
            continue
    return {p: f for p, f in files.items() if f["status"] != "binary"}


def changed_head_lines(file):
    """(set of head line numbers that are added, list of gaps p: a deletion between head lines p and p+1)."""
    added, gaps = set(), []
    for hunk in file["hunks"]:
        n, in_run = hunk["ns"], False
        if hunk["nl"] == 0:
            n = hunk["ns"] + 1  # ns is the line before the deletion
        for tag, _ in hunk["lines"]:
            if tag == "-":
                if not in_run:
                    gaps.append(n - 1)
                in_run = True
                continue
            in_run = False
            if tag == "+":
                added.add(n)
            n += 1
    return added, gaps


def head_to_base(hunks, n):
    """Base line number of an unchanged head line n."""
    offset = 0
    for hunk in hunks:
        end = hunk["ns"] + hunk["nl"] - 1 if hunk["nl"] else hunk["ns"]
        if end < n:
            offset += hunk["nl"] - hunk["ol"]
        elif hunk["ns"] <= n <= end and hunk["nl"]:
            old, new = hunk["os"], hunk["ns"]
            for tag, _ in hunk["lines"]:
                if tag == "-":
                    old += 1
                elif tag == "+":
                    new += 1
                else:
                    if new == n:
                        return old
                    old, new = old + 1, new + 1
            return None
    return n - offset


# ---------------------------------------------------------------- excerpts

def norm(text):
    return " ".join(text.split())


def locate(lines, anchor, hint, where):
    """1-based (first, last) line of the anchor in lines (matches ignore whitespace runs)."""
    wanted = [norm(a) for a in anchor.split("\n") if a.strip()]
    if not wanted:
        raise StoryError("%s: empty anchor" % where)
    have = [norm(l) for l in lines]
    found = []
    for i in range(len(have) - len(wanted) + 1):
        ok = True
        for k, w in enumerate(wanted):
            h = have[i + k]
            if len(wanted) == 1:
                ok = w in h
            elif k == 0:
                ok = h.endswith(w)
            elif k == len(wanted) - 1:
                ok = h.startswith(w)
            else:
                ok = h == w
            if not ok:
                break
        if ok:
            found.append(i + 1)
    if not found:
        raise StoryError("%s: anchor not found: %r" % (where, anchor[:80]))
    if len(found) > 1:
        if hint is None:
            raise StoryError("%s: anchor is ambiguous (%d matches, lines %s); add `line`" % (where, len(found), found[:5]))
        found.sort(key=lambda n: abs(n - hint))
    return found[0], found[0] + len(wanted) - 1


def excerpt_range(lines, entry, where, default_after):
    first, last = locate(lines, entry["anchor"], entry.get("line"), where)
    start = max(1, first - int(entry.get("lines_before", 0)))
    if entry.get("end_anchor"):
        tail = lines[first - 1:]
        e_first, _ = locate(tail, entry["end_anchor"], None, where + " end_anchor")
        end = first - 1 + e_first + int(entry.get("lines_after", 0))
    else:
        end = last + int(entry.get("lines_after", default_after))
    end = min(end, len(lines))
    if end < start:
        raise StoryError("%s: end_anchor is above anchor" % where)
    return start, end


def intersects(start, end, added, gaps):
    if any(start <= n <= end for n in added):
        return True
    return any(start <= p + 1 and end >= p for p in gaps)


# ---------------------------------------------------------------- markdown

class Images:
    def __init__(self, story_dir, out):
        self.dir, self.out, self.taken, self.done = Path(story_dir).resolve(), out, set(), {}
        self.files = {}

    def src(self, ref, where):
        if ref.startswith(ARTIFACTS):
            return ref
        if re.match(r"^[a-z][a-z0-9+.-]*:", ref, re.I) or ref.startswith("//"):
            raise PrivacyError("%s: image URL %r is not allowed (only local files and %s)" % (where, ref, ARTIFACTS))
        if ref.startswith("~") or ref.startswith("/") or ref.startswith("\\") or re.match(r"^[A-Za-z]:", ref):
            raise PrivacyError("%s: image path %r must be relative to the story directory" % (where, ref))
        path = (self.dir / ref).resolve()
        if path != self.dir and self.dir not in path.parents:
            raise PrivacyError("%s: image %r is outside the story directory" % (where, ref))
        if str(path) in self.done:
            return self.done[str(path)]
        if not path.is_file():
            raise StoryError("%s: image not found: %s" % (where, ref))
        data = path.read_bytes()
        suffix = next((s for m, s in IMAGE_MAGIC if data.startswith(m)), None)
        if suffix is None and data[:4] == b"RIFF" and data[8:12] == b"WEBP":
            suffix = ".webp"
        if suffix is None:
            raise StoryError("%s: %s is not a PNG/JPEG/GIF/WebP image" % (where, ref))
        stem = re.sub(r"[^A-Za-z0-9_-]", "_", path.stem).strip("._")[:60] or "image"
        name, n = stem + suffix, 1
        while name.lower() in self.taken:
            n += 1
            name = "%s-%d%s" % (stem, n, suffix)
        self.taken.add(name.lower())
        self.files[name] = data
        self.done[str(path)] = "img/" + name
        return "img/" + name


    def flush(self):
        if self.files:
            (self.out / "img").mkdir(parents=True, exist_ok=True)
            for name, data in self.files.items():
                (self.out / "img" / name).write_bytes(data)


class Markdown:
    """The markdown subset of the story: paragraphs, ###/#### headings, lists, fences, images, inline marks."""

    def __init__(self, images, public_repo):
        self.images, self.public_repo = images, public_repo

    def inline(self, text, where, step=None, counts=None):
        esc = html.escape
        parts = re.split(r"(`[^`\n]+`)", text)
        out = []
        for i, part in enumerate(parts):
            if i % 2:
                out.append("<code>%s</code>" % esc(part[1:-1]))
                continue
            s = esc(part, quote=True)
            s = re.sub(r"!\[([^\]]*)\]\(([^)\s]+)\)",
                       lambda m: '<img src="%s" alt="%s">' % (self.images.src(html.unescape(m[2]), where), m[1]), s)
            s = re.sub(r"\[([^\]]+)\]\(([^)\s]+)\)", lambda m: self.link(m, where, step, counts), s)
            s = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", s)
            s = re.sub(r"(?<![\w*])\*([^*\s][^*]*?)\*(?![\w*])", r"<em>\1</em>", s)
            out.append(s)
        return "".join(out)

    def link(self, m, where, step, counts):
        label, url = m[1], html.unescape(m[2])
        cite = re.match(r"^(code|diff|link):(\d+)$", url)
        if cite:
            kind, n = cite[1], int(cite[2])
            if step is None or n < 1 or n > (counts or {}).get(kind, 0):
                raise StoryError("%s: citation %s:%d points at nothing" % (where, kind, n))
            return '<a href="#s%d-%s%d">%s</a>' % (step, kind, n, label)
        if url.startswith("https://") or url.startswith("http://"):
            return '<a href="%s" rel="noopener">%s</a>' % (m[2], label)
        return m[0]

    @staticmethod
    def cells(line):
        """Split a table row on unescaped pipes outside code spans; `\\|` is a literal pipe."""
        line = line.strip()
        if line.startswith("|"):
            line = line[1:]
        out, cur, code, i = [], "", False, 0
        while i < len(line):
            ch = line[i]
            if ch == "\\" and line[i + 1:i + 2] == "|":
                cur += "|"
                i += 2
                continue
            if ch == "`":
                code = not code
            if ch == "|" and not code:
                out.append(cur.strip())
                cur = ""
            else:
                cur += ch
            i += 1
        if cur.strip():
            out.append(cur.strip())
        return out

    SEPARATOR = re.compile(r"^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$")

    def table_at(self, lines, i):
        """True when lines[i] is a GFM table header and lines[i+1] its alignment row."""
        return (i + 1 < len(lines) and "|" in lines[i] and "|" in lines[i + 1]
                and bool(self.SEPARATOR.match(lines[i + 1]))
                and len(self.cells(lines[i])) == len(self.cells(lines[i + 1])))

    def table(self, lines, i, where, step, counts):
        head = self.cells(lines[i])
        align = []
        for c in self.cells(lines[i + 1]):
            align.append("center" if c.startswith(":") and c.endswith(":") else "right" if c.endswith(":")
                         else "left" if c.startswith(":") else "")
        j = i + 2
        rows = []
        while j < len(lines) and lines[j].strip() and "|" in lines[j]:
            rows.append(self.cells(lines[j]))
            j += 1

        def cell(tag, k, text):
            a = ' style="text-align:%s"' % align[k] if align[k] else ""
            return "<%s%s>%s</%s>" % (tag, a, self.inline(text, where, step, counts), tag)

        def row(tag, values):
            values = (values + [""] * len(head))[:len(head)]
            return "<tr>%s</tr>" % "".join(cell(tag, k, v) for k, v in enumerate(values))
        html_ = '<div class="tbl"><table><thead>%s</thead><tbody>%s</tbody></table></div>' % (
            row("th", head), "".join(row("td", r) for r in rows))
        return html_, j

    def render(self, text, where, step=None, counts=None):
        lines = text.replace("\r\n", "\n").split("\n")
        out, i = [], 0
        image_line = re.compile(r"^\s*!\[[^\]]*\]\([^)\s]+\)\s*$")
        while i < len(lines):
            line = lines[i]
            if line.strip().startswith("```"):
                j = i + 1
                while j < len(lines) and not lines[j].strip().startswith("```"):
                    j += 1
                out.append("<pre class=\"code\"><code>%s</code></pre>" % html.escape("\n".join(lines[i + 1:j])))
                i = j + 1
            elif not line.strip():
                i += 1
            elif image_line.match(line):
                j = i
                while j < len(lines) and image_line.match(lines[j]):
                    j += 1
                figures = ["<figure>%s</figure>" % self.inline(l.strip(), where) for l in lines[i:j]]
                out.append('<div class="pair">%s</div>' % "".join(figures) if len(figures) > 1 else figures[0])
                i = j
            elif self.table_at(lines, i):
                block, i = self.table(lines, i, where, step, counts)
                out.append(block)
            elif re.match(r"^#{3,4} ", line):
                level = len(line) - len(line.lstrip("#"))
                out.append("<h%d>%s</h%d>" % (level + 1, self.inline(line[level + 1:], where, step, counts), level + 1))
                i += 1
            elif re.match(r"^\s*([-*]|\d+\.) ", line):
                ordered = bool(re.match(r"^\s*\d+\. ", line))
                items = []
                while i < len(lines) and re.match(r"^\s*([-*]|\d+\.) ", lines[i]):
                    items.append(re.sub(r"^\s*([-*]|\d+\.) ", "", lines[i]))
                    i += 1
                tag = "ol" if ordered else "ul"
                out.append("<%s>%s</%s>" % (tag, "".join("<li>%s</li>" % self.inline(t, where, step, counts)
                                                         for t in items), tag))
            else:
                j = i
                while j < len(lines) and lines[j].strip() and not lines[j].strip().startswith("```") \
                        and not image_line.match(lines[j]) and not re.match(r"^(#{3,4} |\s*([-*]|\d+\.) )", lines[j]) \
                        and not self.table_at(lines, j):
                    j += 1
                out.append("<p>%s</p>" % self.inline("\n".join(lines[i:j]), where, step, counts))
                i = j
        return "\n".join(out)


# ---------------------------------------------------------------- story

def need(story, key, where="story.json"):
    value = story.get(key)
    if value is None or (isinstance(value, (str, list, dict)) and not value):
        raise StoryError("%s: `%s` is missing or empty" % (where, key))
    return value


def need_text(obj, key, where):
    value = obj.get(key)
    if not isinstance(value, str) or not value.strip():
        raise StoryError("%s: `%s` is missing or empty" % (where, key))
    return value


def validate(story):
    need_text(story, "title", "story.json")
    need_text(story, "title_en", "story.json")
    page = need(story, "page")
    for key in ("base", "head", "public_base"):
        need_text(page, key, "story.json page")
    steps = need(story, "steps")
    for n, step in enumerate(steps, 1):
        where = "step %d" % n
        need_text(step, "text", where)
        need_text(step, "text_en", where)
        if step.get("title"):
            need_text(step, "title_en", where)
        for kind in ("code", "links", "diffs"):
            for entry in step.get(kind) or []:
                path = entry.get("file")
                if not isinstance(path, str) or not path or path.startswith("/") or ".." in Path(path).parts:
                    raise StoryError("%s %s: bad `file` %r (repo-relative paths only)" % (where, kind, path))
                if kind != "diffs" and not entry.get("anchor"):
                    raise StoryError("%s %s: `anchor` is required for %s" % (where, kind, path))
    for n, block in enumerate(story.get("story") or [], 1):
        need_text(block, "text", "story block %d" % n)
        need_text(block, "text_en", "story block %d" % n)
        if block.get("title"):
            need_text(block, "title_en", "story block %d" % n)


def strings(value):
    if isinstance(value, str):
        yield value
    elif isinstance(value, dict):
        for k, v in value.items():
            if k not in ("root", "repo"):
                yield from strings(v)
    elif isinstance(value, list):
        for v in value:
            yield from strings(v)


PROSE_NEEDLES = ("/Users/", "/home/", ".treehouse", "_worktrees", "~/M/")


def home_needles():
    needles = {os.path.expanduser("~")}
    try:
        import getpass
        needles.add("/Users/" + getpass.getuser())
    except Exception:
        pass
    return [n for n in needles if len(n) > 1] + [".treehouse", "_worktrees", "~/M/"]


def wip_hit(text, public_repo):
    if re.search(r"MuseScore-wip", text, re.I) or re.search(r"github\.com[:/]prodoelmit", text, re.I):
        return "reference to the private repository"
    return None


def check_story_strings(story, public_repo):
    for text in strings(story):
        if wip_hit(text, public_repo):
            raise PrivacyError("story.json: " + wip_hit(text, public_repo))
        for needle in PROSE_NEEDLES + tuple(home_needles()):
            if needle in text:
                raise PrivacyError("story.json: path %r in the text" % needle)


def check_html(page_html, public_repo):
    if wip_hit(page_html, public_repo):
        raise PrivacyError("page: " + wip_hit(page_html, public_repo))
    for needle in home_needles():
        if needle in page_html:
            raise PrivacyError("page: path %r in the page" % needle)
    allowed = re.compile(r"^https://github\.com/%s/(blob|issues|pull|commit)/" % re.escape(public_repo), re.I)
    for url in re.findall(r"(?:href|src)=\"(https?://[^\"]+)\"", page_html):
        url = html.unescape(url)
        if re.match(r"^https?://(www\.)?github\.com/", url, re.I) and not allowed.match(url):
            raise PrivacyError("page: github link %r is not a public %s link" % (url, public_repo))


def check_public_base(repo, public_sha, public_repo, upstream_remote):
    """The public base must be a commit that is on the upstream remote's refs, known locally."""
    remotes = git(repo, "remote").stdout.decode().split()
    upstream = []
    for name in remotes:
        urls = git(repo, "remote", "get-url", "--all", name, check=False).stdout.decode().split()
        if any(UPSTREAM_URL.search(u) for u in urls) and (upstream_remote in (None, name)):
            upstream.append(name)
    if not upstream:
        raise PrivacyError("no remote of the repository points at upstream %s" % public_repo)
    for name in upstream:
        refs = git(repo, "for-each-ref", "--contains", public_sha, "--format=%(refname)", "refs/remotes/" + name,
                   check=False).stdout.decode().split()
        if refs:
            return
    raise PrivacyError("public_base %s is not on an upstream ref; fetch origin or pick a commit that is on upstream"
                       % public_sha[:12])


# ---------------------------------------------------------------- page

CSS = """
body{font:15px/1.55 system-ui,sans-serif;margin:2em auto;max-width:1100px;padding:0 1em;color:#222}
header{position:sticky;top:0;z-index:10;background:#fff;border-bottom:1px solid #ddd;display:flex;justify-content:space-between;align-items:center;gap:1em;padding:.4em 0}
header h1{font-size:1.15em;margin:0}.links{font-size:13px;margin-top:.15em}.links a+a,.links a+.note{margin-left:1em}
.toggle{white-space:nowrap}.toggle a{display:inline-block;padding:.2em .7em;border:1px solid #888;color:#222;text-decoration:none}
html[data-lang=en] .toggle .b-en,html:not([data-lang=en]) .toggle .b-ru{background:#222;color:#fff}
html[data-lang=en] [lang=ru]{display:none}html:not([data-lang=en]) [lang=en]{display:none}
img,video{max-width:100%;height:auto;border:1px solid #ccc;background:#fff}
figure{margin:.6em 0}.pair{display:flex;gap:1em;align-items:flex-start}.pair figure{flex:1;min-width:0;margin:0}
.step{border-top:1px solid #ddd;margin-top:1.5em;padding-top:.5em}
.box{border:1px solid #ccc;margin:.8em 0;background:#fafafa}
.boxhead{padding:.3em .6em;background:#eee;font-size:13px;overflow-wrap:anywhere}
.badge{display:inline-block;padding:0 .5em;border-radius:3px;color:#fff;background:#57606a;margin:0 .4em}
.badge.change{background:#1a7f37}
pre.code{margin:0;padding:.4em 0;overflow-x:auto;font:12.5px/1.45 ui-monospace,Menlo,monospace}
pre.code .l{display:block;padding:0 .6em;white-space:pre}
pre.code .n{display:inline-block;width:4em;color:#888;user-select:none;text-align:right;margin-right:.8em}
.l.add{background:#e6ffec}.l.del{background:#ffebe9}.l.hunk{background:#ddf4ff;color:#555}.l.hl{background:#fff8c5}
.l.cut{color:#888}
.boxlinks{padding:.3em .6em;font-size:13px}
details{border-top:1px solid #ccc}summary{cursor:pointer;padding:.3em .6em;font-size:13px}
.note,footer{color:#666;font-size:13px;overflow-wrap:anywhere}
.text{white-space:pre-wrap}.sides{display:flex;gap:1em;align-items:flex-start}
.sides figure{flex:1;min-width:0;margin:0}
code{font-family:ui-monospace,Menlo,monospace;font-size:90%}
.tbl{overflow-x:auto;margin:.6em 0}
table{border-collapse:collapse;width:100%;font-size:13.5px}
th,td{border:1px solid #ccc;padding:.3em .55em;vertical-align:top;text-align:left;overflow-wrap:anywhere}
th{background:#eee}tbody tr:nth-child(even){background:#fafafa}
.split{display:block}
.box,.step{scroll-margin-top:7em}
.box:target{outline:3px solid #0969da;outline-offset:-2px}.step:target>h3{background:#fff8c5}
.l:target{outline:2px solid #0969da;outline-offset:-2px}
.back{font-weight:normal;margin-left:.6em;white-space:nowrap}
.refs{font-size:13px;margin:.4em 0}.refs a{margin-right:.9em;white-space:nowrap}
@media (min-width:900px){
html,body{height:100%;overflow:hidden}
body{box-sizing:border-box;display:flex;flex-direction:column;margin:0;max-width:none;padding:0 1em}
header{position:static;flex:none}
.split{flex:1;min-height:0;display:grid;grid-template-columns:minmax(0,5fr) minmax(0,6fr);gap:1.2em}
.pane{min-height:0;overflow-y:auto;overflow-x:hidden;padding:0 .6em 1.5em}
.box,.step{scroll-margin-top:.5em}
.step:first-child{margin-top:0}
}
"""



def pair(ru, en, tag="div"):
    return '<%s lang="ru">%s</%s><%s lang="en">%s</%s>' % (tag, ru, tag, tag, en, tag)


TOGGLE_SLOT = "\0toggle\0"  # not %s: the page text holds code, and code may contain '%'


class Builder:
    def __init__(self, story_path, out, evidence_html="", title_override=None):
        self.story_path, self.out = Path(story_path).resolve(), Path(out).resolve()
        self.evidence, self.title_override = evidence_html, title_override
        self.dir = self.story_path.parent
        try:
            self.story = json.loads(self.story_path.read_text(encoding="utf-8-sig"))
        except (OSError, ValueError) as e:
            raise StoryError("%s: %s" % (story_path, e))
        if not isinstance(self.story, dict):
            raise StoryError("%s: not a JSON object" % story_path)
        validate(self.story)
        self.page = self.story["page"]
        self.public_repo = self.page.get("public_repo") or "musescore/MuseScore"
        ticket = self.story.get("ticket") or {}
        if ticket.get("pr_url"):
            want = "https://github.com/%s/pull/" % self.public_repo
            if not re.fullmatch(re.escape(want) + r"\d+", ticket["pr_url"], re.I):
                raise PrivacyError("ticket.pr_url must be the public upstream PR (%sN), not %r" % (want, ticket["pr_url"]))
            ticket["pr_number"] = ticket["pr_url"].rsplit("/", 1)[1]
        check_story_strings(self.story, self.public_repo)
        repo = self.page.get("repo") or self.story.get("root")
        if not repo:
            raise StoryError("story.json: page.repo (or root) is required")
        self.repo = (self.dir / os.path.expanduser(repo)).resolve()
        if not (self.repo / ".git").exists() and not git(self.repo, "rev-parse", "--git-dir", check=False).returncode == 0:
            raise StoryError("%s: not a git repository" % self.repo)
        self.base = rev(self.repo, self.page["base"]) or self._missing("base")
        self.head = rev(self.repo, self.page["head"]) or self._missing("head")
        self.public = rev(self.repo, self.page["public_base"])
        if not self.public:
            raise PrivacyError("public_base %s is not a commit known locally" % self.page["public_base"])
        check_public_base(self.repo, self.public, self.public_repo, self.page.get("upstream_remote"))
        merge_base = git(self.repo, "merge-base", self.base, self.head, check=False).stdout.decode().strip()
        if merge_base != self.base:
            raise StoryError("page.base must be an ancestor of page.head")
        self.diff = parse_diff(git(self.repo, "diff", "--no-renames", "-U3", self.base + "..." + self.head)
                               .stdout.decode("utf-8", errors="replace"))
        self.images = Images(self.dir, self.out)
        self.md = Markdown(self.images, self.public_repo)
        self.files = {}      # path -> {"K", "lines", "hl": set}
        self.base_ok = {}

    def _missing(self, key):
        raise StoryError("page.%s %s is not a commit in %s" % (key, self.page[key], self.repo))

    # -- base access with the G4(c) check
    def base_lines(self, path):
        if path not in self.base_ok:
            mine, theirs = blob_id(self.repo, self.base, path), blob_id(self.repo, self.public, path)
            if not mine or not theirs or mine != theirs:
                raise PrivacyError("%s differs between the base and public_base %s: not showing it from base"
                                   % (path, self.public[:12]))
            self.base_ok[path] = read_lines(self.repo, self.base, path)
        return self.base_ok[path]

    # -- excerpts
    def resolve(self, step_no, kind, n, entry):
        where = "step %d %s %d (%s)" % (step_no, kind, n, entry["file"])
        path = entry["file"]
        change = self.diff.get(path)
        head_lines = read_lines(self.repo, self.head, path)
        out = {"id": "s%d-%s%d" % (step_no, kind, n), "file": path, "kind": kind, "step": step_no,
               "label": (entry.get("label"), entry.get("label_en") or entry.get("label"))}
        if head_lines is None and change is None:
            raise StoryError("%s: file is neither in head nor in the change" % where)
        if change and (change["status"] in ("added", "deleted") or head_lines is None):
            return dict(out, mode="hunks", hunks=change["hunks"], change=change)
        if not entry.get("anchor"):
            if not change:
                raise StoryError("%s: file is not part of the change; give an anchor" % where)
            return dict(out, mode="hunks", hunks=change["hunks"], change=change)
        after = LINK_LINES_AFTER if kind == "link" else DEFAULT_LINES_AFTER
        start, end = excerpt_range(head_lines, entry, where, after)
        cut = end - start + 1 > MAX_EXCERPT_LINES
        if cut:
            end = start + MAX_EXCERPT_LINES - 1
        if change:
            added, gaps = changed_head_lines(change)
            if intersects(start, end, added, gaps):
                shown = [h for h in change["hunks"]
                         if h["ns"] <= end and (h["ns"] + max(h["nl"], 1) - 1) >= start]
                return dict(out, mode="hunks", hunks=shown, change=change)
        if kind == "diff" and not change:
            raise StoryError("%s: file is not part of the change" % where)
        hunks = change["hunks"] if change else []
        b_start, b_end = head_to_base(hunks, start), head_to_base(hunks, end)
        base = self.base_lines(path)
        if b_start is None or b_end is None or base is None or b_end - b_start != end - start \
                or base[b_start - 1:b_end] != head_lines[start - 1:end]:
            raise StoryError("%s: the excerpt is not really outside the change" % where)
        info = self.files.setdefault(path, {"K": len(self.files) + 1, "lines": base, "hl": set()})
        info["hl"].update(range(b_start, b_end + 1))
        return dict(out, mode="base", start=b_start, end=b_end, cut=cut)

    # -- rendering
    def numbered(self, cls, number, text):
        n = '<span class="n">%s</span>' % (number if number else "")
        return '<span class="l %s">%s%s</span>' % (cls, n, html.escape(text) or "&#8203;")

    def github(self, path, a, b):
        return "https://github.com/%s/blob/%s/%s#L%d-L%d" % (self.public_repo, self.public, path, a, b)

    def render_excerpt(self, ex):
        ru_label = html.escape(ex["label"][0] or "")
        en_label = html.escape(ex["label"][1] or "")
        label = (" " + pair(ru_label, en_label, "span")) if (ru_label or en_label) else ""
        if ex["mode"] == "base":
            badge = '<span class="badge">%s</span>' % pair("база", "base", "span")
            lines = [self.numbered("", n, self.files[ex["file"]]["lines"][n - 1])
                     for n in range(ex["start"], ex["end"] + 1)]
            if ex.get("cut"):
                lines.append(self.numbered("cut", "", "…"))
            extra = ['<a href="%s" rel="noopener">GitHub</a>' % self.github(ex["file"], ex["start"], ex["end"])]
            K = self.files[ex["file"]]["K"]
            extra.append('<a href="#f%d-L%d">%s</a>' % (K, ex["start"], pair("файл целиком", "whole file", "span")))
            head = "%s:%d-%d" % (ex["file"], ex["start"], ex["end"])
            body = '<pre class="code">%s</pre>' % "".join(lines)
            fold = self.fold(ex["file"], ex)
        else:
            badge = '<span class="badge change">%s</span>' % pair("правка", "change", "span")
            head = ex["file"]
            parts, budget, hidden = [], MAX_HUNK_LINES, 0
            public_same = blob_id(self.repo, self.base, ex["file"]) == blob_id(self.repo, self.public, ex["file"]) \
                and blob_id(self.repo, self.base, ex["file"]) is not None
            for h in ex["hunks"]:
                title = "@@ -%d,%d +%d,%d @@" % (h["os"], h["ol"], h["ns"], h["nl"])
                if public_same and h["ol"]:
                    title = '<a href="%s" rel="noopener">%s</a>' % (
                        self.github(ex["file"], h["os"], h["os"] + h["ol"] - 1), html.escape(title)) \
                        + " " + pair("старый код", "old code", "span")
                else:
                    title = html.escape(title)
                parts.append('<span class="l hunk">%s</span>' % title)
                old, new = h["os"], h["ns"]
                for tag, text in h["lines"]:
                    if budget <= 0:
                        hidden += 1
                        continue
                    budget -= 1
                    if tag == "-":
                        parts.append(self.numbered("del", old, "-" + text)); old += 1
                    elif tag == "+":
                        parts.append(self.numbered("add", new, "+" + text)); new += 1
                    else:
                        parts.append(self.numbered("ctx", new, " " + text)); old += 1; new += 1
            if hidden:
                parts.append('<span class="l cut">%s</span>' % pair("ещё строк не показано: %d" % hidden,
                                                                    "%d more lines not shown" % hidden, "span"))
            body = '<pre class="code">%s</pre>' % "".join(parts)
            extra, fold = [], ""
        links = '<div class="boxlinks">%s</div>' % " &middot; ".join(extra) if extra else ""
        back = '<a class="back" href="#step%d">&larr; %s</a>' % (
            ex["step"], pair("шаг %d" % ex["step"], "step %d" % ex["step"], "span"))
        return ('<div class="box" id="%s"><div class="boxhead"><code>%s</code>%s%s%s</div>%s%s%s</div>'
                % (ex["id"], html.escape(head), badge, label, back, body, links, fold))

    def refs(self, items):
        """Links from a step's text to its code blocks on the other pane (plain #anchors)."""
        if not items:
            return ""
        links = []
        for ex in items:
            name = ex["file"].rsplit("/", 1)[-1]
            if ex["mode"] == "base":
                name = "%s:%d-%d" % (name, ex["start"], ex["end"])
            links.append('<a href="#%s"><code>%s</code></a>' % (ex["id"], html.escape(name)))
        return '<p class="refs">%s %s</p>' % (pair("Код:", "Code:", "span"), " ".join(links))

    def fold(self, path, ex):
        info = self.files[path]
        if info.get("emitted"):
            return ""
        info["emitted"] = True
        if sum(len(l) + 1 for l in info["lines"]) > MAX_FOLD_BYTES:
            return ""
        rows = []
        for n, text in enumerate(info["lines"], 1):
            cls = "hl" if n in info["hl"] else ""
            rows.append('<span class="l %s" id="f%d-L%d"><span class="n">%d</span>%s</span>'
                        % (cls, info["K"], n, n, html.escape(text) or "&#8203;"))
        summary = pair("файл целиком (база): %s, %d строк" % (html.escape(path), len(info["lines"])),
                       "whole file (base): %s, %d lines" % (html.escape(path), len(info["lines"])), "span")
        return '<details id="f%d"><summary>%s</summary><pre class="code">%s</pre></details>' % (
            info["K"], summary, "".join(rows))

    def block(self, ru_title, en_title, ru_text, en_text, where, step=None, counts=None, tag="h3"):
        head = ""
        if ru_title:
            head = "<%s>%s</%s>" % (tag, pair(html.escape(ru_title), html.escape(en_title or ru_title), "span"), tag)
        return head + pair(self.md.render(ru_text, where + " (ru)", step, counts),
                           self.md.render(en_text, where + " (en)", step, counts))

    def header_links(self, ticket):
        """Header line: the public upstream PR, the issue; a note instead of the PR while it is not open."""
        out = []
        if ticket.get("pr_url"):
            out.append('<a href="%s" rel="noopener">%s</a>' % (html.escape(ticket["pr_url"], quote=True),
                       pair("PR #%s" % ticket["pr_number"], "PR #%s" % ticket["pr_number"], "span")))
        if ticket.get("url"):
            out.append('<a href="%s" rel="noopener">%s</a>' % (html.escape(ticket["url"], quote=True),
                       html.escape("#%s" % ticket.get("number", ticket["url"]))))
        if not ticket.get("pr_url"):
            out.append('<span class="note">%s</span>' % pair("PR ещё не открыт", "PR is not open yet", "span"))
        return '<div class="links">%s</div>' % " ".join(out)

    def build(self):
        story, steps = self.story, self.story["steps"]
        resolved = []   # per step: list of excerpts
        for s_no, step in enumerate(steps, 1):
            items, counts = [], {}
            for kind, key in (("code", "code"), ("link", "links"), ("diff", "diffs")):
                for n, entry in enumerate(step.get(key) or [], 1):
                    items.append(self.resolve(s_no, kind, n, entry))
                counts[kind] = len(step.get(key) or [])
            resolved.append((items, counts))

        story_html = "".join('<div class="block">%s</div>' % self.block(
            b.get("title"), b.get("title_en"), b["text"], b["text_en"], "story block %d" % n, tag="h3")
            for n, b in enumerate(story.get("story") or [], 1))
        journey, code_boxes = [], []
        for s_no, (step, (items, counts)) in enumerate(zip(steps, resolved), 1):
            ru_t, en_t = step.get("title"), step.get("title_en")
            title = "%d. %s" % (s_no, ru_t) if ru_t else None
            title_en = "%d. %s" % (s_no, en_t) if en_t else None
            if not ru_t:
                title, title_en = str(s_no) + ".", str(s_no) + "."
            journey.append('<div class="step" id="step%d">%s%s</div>' % (
                s_no, self.block(title, title_en, step["text"], step["text_en"], "step %d" % s_no, s_no, counts, "h3"),
                self.refs(items)))
            code_boxes.extend(self.render_excerpt(ex) for ex in items)

        title_ru = self.title_override or story["title"]
        links = self.header_links(story.get("ticket") or {})
        short = lambda sha: sha[:10]
        footer = ('<footer><hr>%s <a href="https://github.com/%s/commit/%s" rel="noopener"><code>%s</code></a>'
                  ' &middot; %s <code>%s</code></footer>' % (
                      pair("публичная база", "public base", "span"), self.public_repo, self.public,
                      short(self.public), pair("правка", "change", "span"), short(self.head)))
        toggle = ('<nav class="toggle"><a class="b-ru" href="%s" hreflang="ru">RU</a>'
                  '<a class="b-en" href="%s" hreflang="en">EN</a></nav>')
        # two panes that scroll on their own: the story on the left, all code on the right
        body = ('<header><div><h1>%s</h1>%s</div>%s</header>\n<main class="split">\n'
                '<div class="pane" id="textpane" tabindex="0">\n<section id="story">%s</section>\n'
                '<section id="journey">%s</section>\n<section id="evidence">%s</section>\n%s\n</div>\n'
                '<div class="pane" id="codepane" tabindex="0">\n<section id="code">%s</section>\n</div>\n</main>' % (
                    pair(html.escape(title_ru), html.escape(story["title_en"]), "span"), links, TOGGLE_SLOT,
                    story_html, "\n".join(journey), self.evidence, footer, "\n".join(code_boxes)))
        pages = {}
        for lang, prefix, ru_href, en_href in (("ru", "", "./index.html", "en/index.html"), ("en", "../", "../index.html", "./index.html")):
            text = body.replace(TOGGLE_SLOT, toggle % (ru_href, en_href))
            if prefix:  # the English page lives in en/, so bundle-relative links climb one level
                text = re.sub(r'(src|href)="(?!https?:|#|\.\.?/|/|data:)', lambda m: '%s="%s' % (m[1], prefix), text)
            pages[lang] = ('<!doctype html>\n<html lang="%s" data-lang="%s">\n<head>\n<meta charset="utf-8">\n'
                           '<meta name="viewport" content="width=device-width, initial-scale=1">\n<title>%s</title>\n'
                           '<style>%s</style>\n</head>\n<body>\n%s\n</body>\n</html>\n'
                           % (lang, lang, html.escape(title_ru if lang == "ru" else story["title_en"]), CSS, text))
        page = pages["ru"]
        for text in pages.values():
            check_html(text, self.public_repo)
            if len(text.encode()) > MAX_PAGE_BYTES:
                raise StoryError("the page is larger than 5 MiB; use fewer or shorter excerpts")
        self.out.mkdir(parents=True, exist_ok=True)
        (self.out / "en").mkdir(exist_ok=True)
        self.images.flush()
        (self.out / "index.html").write_text(pages["ru"], encoding="utf-8")
        (self.out / "en" / "index.html").write_text(pages["en"], encoding="utf-8")
        return self.out / "index.html"


def build(story_path, out_dir, evidence_html="", title_override=None):
    """Write out_dir/index.html (+ img/). Raises StoryError or PrivacyError; writes nothing then."""
    return Builder(story_path, out_dir, evidence_html, title_override).build()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("story")
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--title")
    args = parser.parse_args(argv)
    try:
        print(build(args.story, args.out, title_override=args.title))
    except (StoryError, PrivacyError) as e:
        print("ticket-page: %s: %s" % ("refused" if isinstance(e, PrivacyError) else "bad story", e), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
