#!/bin/sh
# Prints one line per question asked in the Code Journey tool window of ANY IDE project: the feed is the one
# global file ~/.code-journey/questions.jsonl, each line carrying the "project" it was asked in. It does not
# depend on the working directory. tail -F waits for a file or directory that is not there yet and follows
# the file across rotations. Old lines are skipped (-n0): the agent drains pending questions with
# get_questions(claim=true). $1 or $CODE_JOURNEY_FEED may name another file.
feed=${1:-${CODE_JOURNEY_FEED:-$HOME/.code-journey/questions.jsonl}}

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
