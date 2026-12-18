#!/usr/bin/env python3 -I
"""Proof that browser_check.mjs never leaves a headless browser or a profile dir behind.
Each scenario runs node with a private TMPDIR; afterwards `ps` must show no process whose command line mentions that
TMPDIR (the shell's --user-data-dir) and the TMPDIR must hold no tp-chrome-* dir. Only chrome-headless-shell is ever
started; Google Chrome.app is not touched. Skips when the shell is not installed."""
import glob, os, shutil, signal, subprocess, sys, tempfile, textwrap, time, unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
CHECK = HERE / "browser_check.mjs"
BUNDLE = Path(os.environ.get("TP_BUNDLE", Path.home() / "musescore-artifacts/page-example/bundle-v3"))
SHELL = os.environ.get("CHROME_HEADLESS_SHELL") or next(iter(sorted(glob.glob(
    str(Path.home() / ".cache/ticket-page/chrome-headless-shell/*/*/chrome-headless-shell")), reverse=True)), None)


def procs(tmp):
    out = subprocess.run(["ps", "-axo", "pid=,command="], capture_output=True, text=True).stdout
    return [l for l in out.splitlines() if tmp in l and "ps -axo" not in l]


def wait_gone(tmp, secs=6):
    end = time.time() + secs
    while time.time() < end:
        if not procs(tmp) and not glob.glob(tmp + "/tp-chrome-*"):
            return True
        time.sleep(0.25)
    return False


@unittest.skipUnless(SHELL and BUNDLE.exists() and shutil.which("node"), "chrome-headless-shell, node or the bundle missing")
class Cleanup(unittest.TestCase):
    def setUp(self):
        self.tmp = os.path.realpath(tempfile.mkdtemp(prefix="tp-cleanup-"))
        self.env = dict(os.environ, TMPDIR=self.tmp, CHROME_HEADLESS_SHELL=SHELL)

    def tearDown(self):
        if procs(self.tmp):  # never leave anything behind, even when a test failed
            subprocess.run(["pkill", "-9", "-f", self.tmp])
        shutil.rmtree(self.tmp, ignore_errors=True)

    def start(self, fault=None, extra_env=None, cmd=None):
        env = dict(self.env, **({"TP_TEST_FAULT": fault} if fault else {}), **(extra_env or {}))
        return subprocess.Popen(cmd or ["node", str(CHECK), str(BUNDLE)], env=env, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True)

    def wait_up(self):
        end = time.time() + 20
        while time.time() < end:
            if glob.glob(self.tmp + "/tp-chrome-*") and any("remote-debugging" in l for l in procs(self.tmp)):
                return
            time.sleep(0.2)
        self.fail("browser never came up")

    def assertClean(self, label):
        listing = "\n".join(procs(self.tmp))
        self.assertTrue(wait_gone(self.tmp), f"{label}: left behind:\n{listing}\n{glob.glob(self.tmp + '/tp-chrome-*')}")

    def test_normal_run(self):
        self.env.pop("CHROME_HEADLESS_SHELL")  # also proves the default cache lookup
        p = self.start(); out, _ = p.communicate(timeout=120)
        self.assertEqual(p.returncode, 0, out); self.assertClean("normal")

    def test_failing_check(self):
        p = self.start("fail"); out, _ = p.communicate(timeout=120)
        self.assertEqual(p.returncode, 1, out); self.assertClean("failing check")

    def test_exception(self):
        p = self.start("exception"); out, _ = p.communicate(timeout=120)
        self.assertEqual(p.returncode, 1, out); self.assertIn("injected exception", out); self.assertClean("exception")

    def test_signals(self):
        for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
            with self.subTest(sig=sig.name):
                p = self.start("hold"); self.wait_up()
                p.send_signal(sig); p.communicate(timeout=20)
                self.assertClean(sig.name)

    def test_sigkill_of_node(self):
        p = self.start("hold"); self.wait_up()
        p.kill(); p.communicate(timeout=20)
        self.assertClean("SIGKILL node")

    def test_sigkill_of_python_parent(self):
        code = textwrap.dedent(f"""
            import subprocess, sys
            subprocess.run(["node", {str(CHECK)!r}, {str(BUNDLE)!r}], timeout=300)
        """)
        p = self.start("hold", {"TP_WATCH_PARENT": "1"}, [sys.executable, "-I", "-c", code])
        self.wait_up()
        p.kill(); p.communicate(timeout=20)
        self.assertClean("SIGKILL python parent")

    def test_missing_shell_skips_and_starts_nothing(self):
        env = dict(self.env, CHROME_HEADLESS_SHELL=self.tmp + "/nope")
        r = subprocess.run(["node", str(CHECK), str(BUNDLE)], env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(r.returncode, 0); self.assertIn("SKIP", r.stdout)
        self.assertNotIn("Google Chrome", " ".join(procs(self.tmp)))
        self.assertEqual(glob.glob(self.tmp + "/tp-chrome-*"), [])


if __name__ == "__main__":
    unittest.main(verbosity=2)
