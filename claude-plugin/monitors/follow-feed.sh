#!/bin/sh
# Prints one line per question asked in the Code Journey tool window of the project in directory $1.
# The feed is ~/.code-journey/feed/<key>.jsonl, <key> being the first 16 hex digits of the SHA-256 of the
# IDE project's base path, exactly as the IDE writes it (no realpath). $1 may be a subdirectory or a symlinked
# spelling of that path, so the script follows the feed of the nearest ancestor (of $1, then of its physical
# path) that already has one, and says on stderr which directory that is. If none has a feed yet, it waits for
# the one of $1 itself. Old lines are skipped (-n0): the agent drains pending questions with get_questions.
dir=${1%/}
[ -n "$dir" ] || { echo "follow-feed: no project directory" >&2; exit 1; }
feeds=${CODE_JOURNEY_FEED_DIR:-$HOME/.code-journey/feed}

feed_of() {
  if command -v shasum >/dev/null 2>&1; then
    hash=$(printf %s "$1" | shasum -a 256)
  else
    hash=$(printf %s "$1" | sha256sum)
  fi
  printf '%s/%s.jsonl' "$feeds" "$(printf %s "$hash" | cut -c1-16)"
}

# Echoes the nearest ancestor-or-self of $1 whose feed exists.
nearest() {
  d=$1
  while :; do
    [ -f "$(feed_of "$d")" ] && { printf %s "$d"; return 0; }
    d=${d%/*}
    [ -n "$d" ] || return 1
  done
}

follow=$(nearest "$dir")
if [ -z "$follow" ]; then
  phys=$(cd "$dir" 2>/dev/null && pwd -P)
  [ -n "$phys" ] && [ "$phys" != "$dir" ] && follow=$(nearest "$phys")
fi
if [ -z "$follow" ]; then
  follow=$dir
  echo "follow-feed: no feed found for $dir or its parents; waiting for the one of $dir" >&2
elif [ "$follow" != "$dir" ]; then
  echo "follow-feed: following the feed of $follow (for $dir)" >&2
fi
feed=$(feed_of "$follow")

# tail and grep run in the background so that a signal reaches the trap and takes both down with the script.
fifo_dir=$(mktemp -d) || exit 1
mkfifo "$fifo_dir/f" || exit 1
tail -n0 -F "$feed" 2>/dev/null >"$fifo_dir/f" &
tail_pid=$!
grep --line-buffered '"question_id"' <"$fifo_dir/f" &
grep_pid=$!
trap 'kill "$tail_pid" "$grep_pid" 2>/dev/null; rm -rf "$fifo_dir"' EXIT
trap 'exit 143' TERM INT HUP
wait "$grep_pid"
