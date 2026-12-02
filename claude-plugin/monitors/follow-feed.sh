#!/bin/sh
# Prints one line per question asked in the Code Journey tool window of the IDE projects this session follows:
# the feed is the one global file ~/.code-journey/questions.jsonl, each line carrying the "project" it was asked in.
# It does not depend on the working directory. tail -F waits for a file or directory that is not there yet and
# follows the file across rotations. Old lines are skipped (-n0): the agent drains pending questions with
# get_questions(claim=true). $1 or $CODE_JOURNEY_FEED may name another file.
#
# The first output line says this monitor's id. The agent passes it as `owner` to subscribe_questions, which makes
# the IDE write <feed dir>/subscriptions/<id>.patterns, one `"project":"<path>"` per project; from then on only
# lines of those projects are printed (exact paths, no prefixes). Without that file every line is printed.
# The id is generated because a monitor command is not documented to know the session id
# (${CLAUDE_SESSION_ID} is not among the variables a plugin monitor resolves). $CODE_JOURNEY_OWNER overrides it.
feed=${1:-${CODE_JOURNEY_FEED:-$HOME/.code-journey/questions.jsonl}}
subscriptions=${CODE_JOURNEY_SUBSCRIPTIONS:-$(dirname "$feed")/subscriptions}
owner=${CODE_JOURNEY_OWNER:-mon-$(od -An -N6 -tx1 /dev/urandom 2>/dev/null | tr -d ' \n')}
case $owner in
  ''|*[!A-Za-z0-9._-]*|.|..) owner=mon-$$ ;;
esac

# tail and the filter run in the background so that a signal reaches the trap and takes both down with the script.
fifo_dir=$(mktemp -d) || exit 1
mkfifo "$fifo_dir/f" || exit 1
tail -n0 -F "$feed" 2>/dev/null >"$fifo_dir/f" &
tail_pid=$!
(
  while IFS= read -r line; do
    case $line in
      *'"question_id"'*) ;;
      *) continue ;;
    esac
    patterns=$subscriptions/$owner.patterns
    if [ -f "$patterns" ]; then
      printf '%s\n' "$line" | grep -q -F -f "$patterns" || continue
    fi
    printf '%s\n' "$line"
  done <"$fifo_dir/f"
) &
filter_pid=$!
trap 'kill "$tail_pid" "$filter_pid" 2>/dev/null; rm -rf "$fifo_dir"' EXIT
trap 'exit 143' TERM INT HUP
printf 'code-journey monitor ready. Your owner id is %s: pass it as owner to subscribe_questions, get_questions and show_journey.\n' "$owner"
wait "$filter_pid"
