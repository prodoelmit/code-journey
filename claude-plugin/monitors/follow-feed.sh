#!/bin/sh
# Prints one line per question asked in the Code Journey tool window of the project in directory $1.
# The feed is ~/.code-journey/feed/<key>.jsonl, <key> being the first 16 hex digits of the SHA-256 of the
# directory's path; the IDE creates it, and tail -F waits until it is there. Old lines are skipped (-n0): the
# agent drains the pending questions with get_questions.
dir=${1%/}
[ -n "$dir" ] || { echo "follow-feed: no project directory" >&2; exit 1; }
if command -v shasum >/dev/null 2>&1; then
  hash=$(printf %s "$dir" | shasum -a 256)
else
  hash=$(printf %s "$dir" | sha256sum)
fi
key=$(printf %s "$hash" | cut -c1-16)
feed="${CODE_JOURNEY_FEED_DIR:-$HOME/.code-journey/feed}/$key.jsonl"
tail -n0 -F "$feed" 2>/dev/null | grep --line-buffered '"question_id"'
