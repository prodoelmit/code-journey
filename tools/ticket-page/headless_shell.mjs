// Locates chrome-headless-shell: CHROME_HEADLESS_SHELL, else the newest install under ~/.cache/ticket-page.
// Google Chrome.app is deliberately never considered: a running Chrome blocks the human's own Chrome on macOS.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export function findShell() {
  const env = process.env.CHROME_HEADLESS_SHELL;
  if (env) return fs.existsSync(env) ? env : null;
  const root = path.join(os.homedir(), '.cache', 'ticket-page', 'chrome-headless-shell');
  if (!fs.existsSync(root)) return null;
  const found = [];
  for (const v of fs.readdirSync(root).sort().reverse())
    if (fs.statSync(path.join(root, v)).isDirectory())
    for (const d of fs.readdirSync(path.join(root, v)))
      for (const f of ['chrome-headless-shell', 'chrome-headless-shell.exe']) {
        const p = path.join(root, v, d, f);
        if (fs.existsSync(p)) found.push(p);
      }
  return found[0] || null;
}
