"""Tests for ticket_page.py. Run: python3 -I tools/ticket-page/test_ticket_page.py  (stdlib + git, no network)."""

import glob
import re
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import ticket_page as tp  # noqa: E402

PNG = b"\x89PNG\r\n\x1a\n" + b"\0" * 32
os.environ["GIT_SSH_COMMAND"] = "false"  # any network use fails loudly


def lines(prefix, n):
    return "".join("int %s%02d() { return %d; }\n" % (prefix, i, i) for i in range(1, n + 1))


class Repo:
    """U (public, origin/main) -> B (wip root, U minus .github) -> H (the change)."""

    def __init__(self, root):
        self.root = Path(root) / "repo"
        self.root.mkdir()
        self.g("init", "-q", "-b", "main")
        for k, v in (("user.name", "t"), ("user.email", "t@t"), ("commit.gpgsign", "false")):
            self.g("config", k, v)
        self.write("src/a.cpp", lines("a", 30))
        self.write("src/b.cpp", lines("b", 30))
        self.write("src/dup.cpp", "int same();\nint x;\nint same();\n")
        self.write("src/gone.cpp", lines("g", 12))
        self.write("src/long.cpp", lines("l", 100))
        self.write(".github/workflows/x.yml", "name: x\n")
        self.U = self.commit("public")
        self.g("update-ref", "refs/remotes/origin/main", self.U)
        self.g("remote", "add", "origin", "git@github.com:musescore/musescore")
        self.g("remote", "add", "private", "git@github.com:prodoelmit/MuseScore-wip")
        self.g("remote", "add", "fork", "git@github.com:prodoelmit/MuseScore")
        self.g("checkout", "-q", "--orphan", "wip")
        shutil.rmtree(self.root / ".github")
        self.B = self.commit("wip snapshot")
        a = lines("a", 30).split("\n")
        a[19] = "HEADONLY_A_20 changed;"           # line 20 changed
        a[4:4] = ["int added1();", "int added2();"]  # two lines inserted after line 4
        self.write("src/a.cpp", "\n".join(a))
        b = lines("b", 30).split("\n")
        b[24] = "HEADONLY_B_25 changed;"
        self.write("src/b.cpp", "\n".join(b))
        self.write("src/new.cpp", "int brand_new();\nint other_new();\n")
        g = lines("g", 12).split("\n")
        del g[5:7]                                  # lines 6-7 deleted
        self.write("src/gone.cpp", "\n".join(g))
        self.H = self.commit("change")

    def g(self, *args):
        return subprocess.run(["git", "-C", str(self.root), *args], check=True, capture_output=True,
                              text=True).stdout.strip()

    def write(self, path, text):
        p = self.root / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)

    def commit(self, message):
        self.g("add", "-A")
        self.g("commit", "-q", "-m", message)
        return self.g("rev-parse", "HEAD")


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.repo = Repo(self.tmp)
        self.dir = Path(self.tmp) / "story"
        self.dir.mkdir()

    def story(self, steps, **extra):
        data = {"title": "Тикет", "title_en": "Ticket", "root": str(self.repo.root),
                "page": {"repo": str(self.repo.root), "base": self.repo.B, "head": self.repo.H,
                         "public_base": self.repo.U},
                "steps": steps}
        data.update(extra)
        return data

    def step(self, **kw):
        return dict({"text": "Текст", "text_en": "Text"}, **kw)

    def build(self, data, evidence=""):
        path = self.dir / "story.json"
        path.write_text(json.dumps(data, ensure_ascii=False))
        out = Path(self.tmp) / "out"
        shutil.rmtree(out, ignore_errors=True)
        tp.build(path, out, evidence_html=evidence)
        return (out / "index.html").read_text()

    def refused(self, data, exc=tp.StoryError, needle=""):
        with self.assertRaises(exc) as cm:
            self.build(data)
        self.assertIn(needle, str(cm.exception))
        self.assertFalse((Path(self.tmp) / "out" / "index.html").exists())


class Excerpts(Base):
    def test_outside_is_base_text_with_github_link_and_one_fold(self):
        page = self.build(self.story([
            self.step(code=[{"file": "src/b.cpp", "anchor": "int b05()", "line": 5}]),
            self.step(code=[{"file": "src/b.cpp", "anchor": "int b10()", "line": 10}])]))
        self.assertIn("int b05()", page)
        self.assertIn("https://github.com/musescore/MuseScore/blob/%s/src/b.cpp#L5-L14" % self.repo.U, page)
        self.assertEqual(page.count("<details"), 1)
        self.assertIn('href="#f1-L10"', page)
        self.assertEqual(page.count('id="f1-L5"'), 1)

    def test_line_shift_uses_base_numbers(self):
        # head line 30 is base line 28 (two lines were inserted above)
        page = self.build(self.story([self.step(code=[{"file": "src/a.cpp", "anchor": "int a28()", "line": 30,
                                                       "lines_after": 1}])]))
        self.assertIn("src/a.cpp:28-29", page)
        self.assertIn("#L28-L29", page)

    def test_head_only_line_never_rendered_outside(self):
        page = self.build(self.story([self.step(code=[{"file": "src/b.cpp", "anchor": "int b05()"}])]))
        self.assertNotIn("HEADONLY_B_25", page)
        self.assertNotIn("HEADONLY_A_20", page)

    def test_inside_shows_only_the_hunk(self):
        page = self.build(self.story([self.step(diffs=[{"file": "src/b.cpp", "anchor": "HEADONLY_B_25"}])]))
        self.assertIn("+HEADONLY_B_25 changed;", page)
        self.assertIn("-int b25()", page)
        self.assertIn("@@ -22,7 +22,7 @@", page)
        self.assertIn("#L22-L28", page)   # old code link
        self.assertNotIn("int b01()", page)
        self.assertNotIn("<details", page)

    def test_partly_inside_becomes_hunks(self):
        page = self.build(self.story([self.step(code=[{"file": "src/b.cpp", "anchor": "int b20()", "lines_after": 8}])]))
        self.assertIn("class=\"badge change\"", page)
        self.assertIn("HEADONLY_B_25", page)

    def test_added_file_and_deleted_lines(self):
        page = self.build(self.story([
            self.step(code=[{"file": "src/new.cpp", "anchor": "int brand_new"}]),
            self.step(code=[{"file": "src/gone.cpp", "anchor": "int g05()", "lines_after": 1}])]))
        self.assertIn("+int brand_new();", page)
        self.assertIn("-int g06()", page)
        self.assertIn("-int g07()", page)

    def test_range_rules(self):
        one = lambda **kw: self.build(self.story([self.step(code=[dict({"file": "src/b.cpp", "anchor": "int b02()"}, **kw)])]))
        self.assertIn("src/b.cpp:2-11", one())
        self.assertIn("src/b.cpp:1-3", one(lines_before=1, lines_after=1))
        self.assertIn("src/b.cpp:2-6", one(end_anchor="int b06()"))
        self.assertIn("src/b.cpp:2-6", one(end_anchor="int b05()", lines_after=1))
        self.assertIn("src/b.cpp:1-19", one(lines_before=1, end_anchor="int b19()"))

    def test_cap_of_60_lines(self):
        page = self.build(self.story([self.step(code=[{"file": "src/long.cpp", "anchor": "int l01()", "lines_after": 99}])]))
        self.assertIn("src/long.cpp:1-60", page)
        self.assertIn("int l60()", page.split("<details")[0])
        self.assertNotIn("int l61()", page.split("<details")[0])
        self.assertIn("…", page)

    def test_anchor_errors(self):
        self.refused(self.story([self.step(code=[{"file": "src/dup.cpp", "anchor": "int same();"}])]), needle="ambiguous")
        page = self.build(self.story([self.step(code=[{"file": "src/dup.cpp", "anchor": "int same();", "line": 3}])]))
        self.assertIn("src/dup.cpp:3-3", page)
        self.refused(self.story([self.step(code=[{"file": "src/b.cpp", "anchor": "nonsense()"}])]), needle="not found")
        self.refused(self.story([self.step(code=[{"file": "src/zzz.cpp", "anchor": "x"}])]), needle="neither")
        self.refused(self.story([self.step(code=[{"file": "../x.cpp", "anchor": "x"}])]), needle="repo-relative")
        self.refused(self.story([self.step(code=[{"file": "/etc/passwd", "anchor": "x"}])]), needle="repo-relative")


class Text(Base):
    def test_markup_and_toggle(self):
        page = self.build(self.story([self.step()]))
        self.assertIn('<html lang="ru" data-lang="ru">', page)
        self.assertIn('<span lang="ru">Тикет</span><span lang="en">Ticket</span>', page)
        self.assertIn("html:not([data-lang=en]) [lang=en]{display:none}", page)
        self.assertNotIn("<script", page)   # the artifact server sandboxes scripts away
        self.assertNotIn("localStorage", page)

    def test_two_pages_and_plain_link_toggle(self):
        ru = self.build(self.story([self.step()]))
        en = (Path(self.tmp) / "out" / "en" / "index.html").read_text()
        self.assertIn('<html lang="en" data-lang="en">', en)
        self.assertIn("<title>Ticket</title>", en)
        self.assertIn("<title>Тикет</title>", ru)
        self.assertIn('<a class="b-ru" href="./index.html" hreflang="ru">RU</a><a class="b-en" href="en/index.html" hreflang="en">EN</a>', ru)
        self.assertIn('<a class="b-ru" href="../index.html" hreflang="ru">RU</a><a class="b-en" href="./index.html" hreflang="en">EN</a>', en)
        self.assertIn("position:sticky", ru)
        # the artifact server has no directory index below the bundle root: every toggle link names index.html
        for page in (ru, en):
            for href in re.findall(r'<nav class="toggle">.*?</nav>', page, re.S)[0].split('href="')[1:]:
                self.assertTrue(href.split('"')[0].endswith("index.html"), href)

    def test_split_view_markup(self):
        ru = self.build(self.story([
            self.step(text="См. [код](code:1)", text_en="See [code](code:1)",
                      code=[{"file": "src/b.cpp", "anchor": "int b05()", "line": 5}]),
            self.step(diffs=[{"file": "src/b.cpp", "anchor": "HEADONLY_B_25"}])]))
        left, right = ru.split('<div class="pane" id="codepane"')
        self.assertIn('id="textpane"', left)
        self.assertIn("<main class=\"split\">", left)
        # story, step texts and the fold-free references are on the left; every code block is on the right
        self.assertIn('id="step1"', left)
        self.assertIn('id="step2"', left)
        self.assertNotIn('class="box"', left)
        self.assertNotIn("<pre", left.split('<section id="journey">')[1].split("</section>")[0])
        self.assertEqual(right.count('class="box"'), 2)
        self.assertIn('id="s1-code1"', right)
        self.assertIn('id="s2-diff1"', right)
        self.assertNotIn('id="step', right)
        # plain #anchor links, both ways; each code block names its step and links back to it
        self.assertIn('<a href="#s1-code1">код</a>', left)
        self.assertIn('<p class="refs">', left)
        self.assertIn('href="#s2-diff1"', left)
        self.assertIn('<a class="back" href="#step1">&larr; <span lang="ru">шаг 1</span><span lang="en">step 1</span></a>', right)
        self.assertIn('href="#step2"', right)
        # the footer belongs to the story pane, the header stays outside both panes
        self.assertIn("<footer>", left)
        self.assertLess(ru.index("</header>"), ru.index('id="textpane"'))
        # css: independent scroll on wide screens, :target marks the block, stacked on narrow screens
        self.assertIn("@media (min-width:900px)", ru)
        self.assertIn("overflow-y:auto", ru)
        self.assertIn(".box:target{outline", ru)
        self.assertNotIn("<script", ru)
        en = (Path(self.tmp) / "out" / "en" / "index.html").read_text()
        self.assertIn('href="#s1-code1"', en)
        self.assertIn('href="#step1"', en)

    def test_percent_in_story_text_is_kept(self):
        ru = self.build(self.story([self.step(text="a `%s` and 100% sure", text_en="a `%s` and 100% sure")]))
        self.assertIn("100% sure", ru)
        self.assertIn('class="b-en"', ru)

    def test_english_page_climbs_to_bundle_assets(self):
        (self.dir / "shot.png").write_bytes(PNG)
        ru = self.build(self.story([self.step(text="![a](shot.png)", text_en="![a](shot.png)")]),
                        evidence='<img src="before/x.png"><a href="#step1">s</a><a href="https://example.org/x">e</a>')
        en = (Path(self.tmp) / "out" / "en" / "index.html").read_text()
        self.assertIn('<img src="img/shot.png"', ru)
        self.assertIn('<img src="../img/shot.png"', en)
        self.assertIn('<img src="../before/x.png">', en)
        self.assertIn('href="#step1"', en)
        self.assertIn('href="https://example.org/x"', en)
        self.assertTrue((Path(self.tmp) / "out" / "img" / "shot.png").is_file())

    def test_header_links_pr_and_issue(self):
        t = {"number": 1, "url": "https://github.com/musescore/MuseScore/issues/1",
             "pr_url": "https://github.com/musescore/MuseScore/pull/42"}
        page = self.build(self.story([self.step()], ticket=t))
        head = page[page.index("<header>"):page.index("</header>")]
        self.assertIn('<a href="https://github.com/musescore/MuseScore/pull/42" rel="noopener">', head)
        self.assertIn("PR #42", head)
        self.assertIn("issues/1", head)
        self.assertNotIn("не открыт", head)

    def test_header_without_pr_says_so(self):
        t = {"number": 1, "url": "https://github.com/musescore/MuseScore/issues/1"}
        page = self.build(self.story([self.step()], ticket=t))
        head = page[page.index("<header>"):page.index("</header>")]
        self.assertIn("issues/1", head)
        self.assertIn("PR ещё не открыт", head)
        self.assertIn("PR is not open yet", head)

    def test_pr_url_must_be_public_upstream_pull(self):
        for url in ("https://github.com/prodoelmit/MuseScore-wip/pull/3", "https://github.com/musescore/MuseScore/issues/3",
                    "https://github.com/musescore/MuseScore/pull/3/files", "https://example.org/pull/3"):
            self.refused(self.story([self.step()], ticket={"pr_url": url}), tp.PrivacyError, "pr_url")

    def test_markdown_escaping_and_citations(self):
        data = self.story([self.step(
            text="<script>x</script> **b** `a<b` [c](code:1)\n\n- one\n- two\n\n```\nint <x>;\n```",
            text_en="en [c](code:1)", code=[{"file": "src/b.cpp", "anchor": "int b05()"}])])
        page = self.build(data)
        self.assertNotIn("<script>x", page)
        self.assertIn("&lt;script&gt;x", page)
        self.assertIn("<strong>b</strong>", page)
        self.assertIn("<code>a&lt;b</code>", page)
        self.assertIn('<a href="#s1-code1">c</a>', page)
        self.assertIn('id="s1-code1"', page)
        self.assertIn("<li>two</li>", page)
        self.assertIn("int &lt;x&gt;;", page)
        self.refused(self.story([self.step(text="[c](diff:3)")]), needle="points at nothing")

    def test_gfm_table(self):
        md = tp.Markdown(None, "o/r")
        table = ("Before.\n\n| Шаг | main | С правкой |\n|---|:-:|--:|\n"
                 "| Отмена 1 | A **b** | `x \\| y` |\n| short |\n\nAfter.")
        out = md.render(table, "t")
        self.assertIn("<th>Шаг</th><th style=\"text-align:center\">main</th>"
                      "<th style=\"text-align:right\">С правкой</th>", out)
        self.assertIn("<td>Отмена 1</td>", out)
        self.assertIn("<strong>b</strong>", out)
        self.assertIn("<code>x | y</code>", out)  # escaped pipe inside code stays one cell
        self.assertIn('<td style="text-align:right"></td>', out)  # short row padded
        self.assertEqual(out.count("<tr>"), 3)
        self.assertIn("<p>Before.</p>", out)
        self.assertIn("<p>After.</p>", out)
        self.assertNotIn("|---", out)
        # a paragraph followed directly by a table is split; a lone pipe line is not a table
        out = md.render("Intro\n| a | b |\n|---|---|\n| 1 | 2 |", "t")
        self.assertIn("<p>Intro</p>", out)
        self.assertIn("<td>2</td>", out)
        out = md.render("a | b\nplain text", "t")
        self.assertNotIn("<table>", out)
        # the table survives a full build, in both languages
        data = self.story([self.step(text="| a | b |\n|---|---|\n| 1 | 2 |", text_en="| c | d |\n|---|---|\n| 3 | 4 |")])
        page = self.build(data)
        self.assertIn("<th>a</th>", page)
        self.assertIn("<td>4</td>", page)
        self.assertNotIn("|---", page)

    def test_images(self):
        (self.dir / "shot.png").write_bytes(PNG)
        (self.dir / "shot2.png").write_bytes(PNG + b"x")
        block = {"title": "Что", "title_en": "What", "text": "![до](shot.png)\n![после](shot2.png)",
                 "text_en": "![before](shot.png)\n![after](shot2.png)"}
        page = self.build(self.story([self.step()], story=[block]))
        self.assertIn('<div class="pair">', page)
        self.assertIn('src="img/shot.png"', page)
        self.assertTrue((Path(self.tmp) / "out" / "img" / "shot2.png").exists())
        self.assertIn("artifacts.prodoelmit.me/x.png", self.build(self.story(
            [self.step(text="![a](https://artifacts.prodoelmit.me/x.png)")])))
        self.refused(self.story([self.step(text="![a](https://evil.example/x.png)")]), tp.PrivacyError, "not allowed")
        self.refused(self.story([self.step(text="![a](missing.png)")]), needle="not found")
        (self.dir / "t.png").write_text("not an image")
        self.refused(self.story([self.step(text="![a](t.png)")]), needle="not a PNG")

    def test_images_confined_to_story_dir(self):
        (self.dir / "sub").mkdir()
        (self.dir / "sub" / "ok.png").write_bytes(PNG)
        self.assertIn('src="img/ok.png"', self.build(self.story([self.step(text="![a](sub/ok.png)")])))
        outside = Path(self.tmp) / "outside.png"
        outside.write_bytes(PNG)
        for ref in (str(outside), "../outside.png", "sub/../../outside.png", "~/outside.png"):
            self.refused(self.story([self.step(text="![a](%s)" % ref)]), tp.PrivacyError)
        (self.dir / "link.png").symlink_to(outside)
        self.refused(self.story([self.step(text="![a](link.png)")]), tp.PrivacyError, "outside the story directory")

    def test_nothing_written_when_refused_late(self):
        (self.dir / "shot.png").write_bytes(PNG)
        self.refused(self.story([self.step(text="![a](shot.png)\nsee /Users/x/y")]), tp.PrivacyError)
        self.assertFalse((Path(self.tmp) / "out").exists())

    def test_required_fields(self):
        self.refused(self.story([{"text": "x"}]), needle="text_en")
        self.refused(self.story([self.step(title="Т")]), needle="title_en")
        self.refused(self.story([]), needle="steps")
        bad = self.story([self.step()])
        del bad["title_en"]
        self.refused(bad, needle="title_en")
        bad = self.story([self.step()])
        del bad["page"]["public_base"]
        self.refused(bad, needle="public_base")
        path = self.dir / "story.json"
        path.write_text("{nope")
        with self.assertRaises(tp.StoryError):
            tp.build(path, Path(self.tmp) / "o2")


class Guard(Base):
    def test_wip_and_home_in_prose(self):
        for text in ("see MuseScore-wip", "https://github.com/prodoelmit/MuseScore/pull/1",
                     "at /Users/someone/x", "in /home/dev/y", "slot .treehouse", os.path.expanduser("~") + "/z"):
            self.refused(self.story([self.step(text=text)]), tp.PrivacyError)
        self.refused(self.story([self.step(text_en="[w](https://github.com/prodoelmit/MuseScore-wip/pull/2)")]),
                     tp.PrivacyError)
        self.refused(self.story([self.step()], story=[{"text": "ok", "text_en": "~/M/x"}]), tp.PrivacyError)

    def test_foreign_github_link_refused(self):
        self.refused(self.story([self.step(text="[x](https://github.com/someone/else/blob/1/a)")]),
                     tp.PrivacyError, "github link")
        page = self.build(self.story([self.step(text="[x](https://github.com/musescore/MuseScore/pull/5)")]))
        self.assertIn("musescore/MuseScore/pull/5", page)

    def test_home_path_in_evidence(self):
        with self.assertRaises(tp.PrivacyError):
            self.build(self.story([self.step()]), evidence="<p>%s/f</p>" % os.path.expanduser("~"))

    def test_public_base_must_be_upstream(self):
        fork_only = self.repo.B   # exists locally, on no upstream ref
        data = self.story([self.step(code=[{"file": "src/b.cpp", "anchor": "int b05()"}])])
        data["page"]["public_base"] = fork_only
        self.repo.g("update-ref", "refs/remotes/fork/main", fork_only)
        self.refused(data, tp.PrivacyError, "not on an upstream ref")
        data["page"]["public_base"] = "0123456789abcdef0123456789abcdef01234567"
        self.refused(data, tp.PrivacyError, "not a commit known locally")

    def test_blob_mismatch_refused(self):
        # a public commit whose a.cpp differs from the base's
        self.repo.g("checkout", "-q", "main")
        self.repo.write("src/a.cpp", lines("a", 31))
        other = self.repo.commit("other public")
        self.repo.g("update-ref", "refs/remotes/origin/main", other)
        data = self.story([self.step(code=[{"file": "src/a.cpp", "anchor": "int a28()", "line": 30}])])
        data["page"]["public_base"] = other
        self.refused(data, tp.PrivacyError, "differs between the base and public_base")
        # an untouched file is fine against the same public base
        data = self.story([self.step(code=[{"file": "src/b.cpp", "anchor": "int b05()"}])])
        data["page"]["public_base"] = other
        self.assertIn("blob/%s/src/b.cpp" % other, self.build(data))

    def test_abbreviated_sha_expanded_and_no_network(self):
        data = self.story([self.step(code=[{"file": "src/b.cpp", "anchor": "int b05()"}])])
        data["page"]["public_base"] = self.repo.U[:9]
        page = self.build(data)
        self.assertIn(self.repo.U, page)
        self.assertNotIn("MuseScore-wip", page)
        self.assertNotIn(str(self.repo.root), page)


class Browser(Base):
    SHELLS = sorted(glob.glob(os.environ.get("CHROME_HEADLESS_SHELL") or str(
        Path.home() / ".cache/ticket-page/chrome-headless-shell/*/*/chrome-headless-shell")), reverse=True)

    def test_real_chrome_under_the_server_csp(self):
        node = shutil.which("node")
        if not node or not self.SHELLS:
            self.skipTest("node or chrome-headless-shell missing (see README); Google Chrome.app is never used")
        import base64
        (self.dir / "shot.png").write_bytes(base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="))
        ticket = {"number": 1, "url": "https://github.com/musescore/MuseScore/issues/1",
                  "pr_url": "https://github.com/musescore/MuseScore/pull/42"}
        self.build(self.story([self.step(text="![a](shot.png) [c](code:1)", text_en="![a](shot.png) [c](code:1)",
                                         code=[{"file": "src/b.cpp", "anchor": "int b05()"}]),
                               self.step(text="Два [c](code:1)", text_en="Two [c](code:1)",
                                         code=[{"file": "src/a.cpp", "anchor": "int a10()"}])], ticket=ticket))
        r = subprocess.run([node, str(HERE / "browser_check.mjs"), str(Path(self.tmp) / "out"), "--expect-pr", "42"],
                           capture_output=True, text=True, timeout=120,
                           env=dict(os.environ, CHROME_HEADLESS_SHELL=self.SHELLS[0], TP_WATCH_PARENT="1"))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


class Bundle(Base):
    TOOL = Path(os.environ.get("ARTIFACT_BUNDLE", Path.home() / ".local/bin/artifact-bundle"))

    def run_tool(self, *args):
        env = dict(os.environ, TICKET_PAGE=str(HERE / "ticket_page.py"))
        return subprocess.run([sys.executable, "-I", str(self.TOOL), *args], capture_output=True, text=True, env=env)

    def test_bundle(self):
        if not self.TOOL.exists():
            self.skipTest("artifact-bundle not installed")
        text = Path(self.tmp) / "t.txt"
        text.write_text("notes <b>")
        out = Path(self.tmp) / "old"
        r = self.run_tool("--title", "T", "--text", str(text), "--out", str(out), "--no-upload")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("notes &lt;b&gt;", (out / "index.html").read_text())
        self.assertNotIn("data-lang", (out / "index.html").read_text())

        story = self.dir / "story.json"
        story.write_text(json.dumps(self.story([self.step(code=[{"file": "src/b.cpp", "anchor": "int b05()"}])]),
                                    ensure_ascii=False))
        out = Path(self.tmp) / "new"
        r = self.run_tool("--story", str(story), "--text", str(text), "--out", str(out), "--no-upload")
        self.assertEqual(r.returncode, 0, r.stderr)
        page = (out / "index.html").read_text()
        self.assertIn('lang="en"', page)
        self.assertIn("notes &lt;b&gt;", page)
        self.assertIn("int b05()", page)
        self.assertTrue(r.stdout.startswith("page "), r.stdout)

        story.write_text("{nope")
        r = self.run_tool("--story", str(story), "--out", str(Path(self.tmp) / "bad"), "--no-upload")
        self.assertNotEqual(r.returncode, 0)
        r = self.run_tool("--no-upload")
        self.assertNotEqual(r.returncode, 0)


if __name__ == "__main__":
    unittest.main()
