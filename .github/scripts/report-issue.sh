#!/usr/bin/env bash
# Opens an issue with this exact title, or comments on the open one that has it, so a weekly finding is one issue
# that collects every week's evidence (release spec 7, 8, 11, 13). Needs GH_TOKEN with issues: write.
#
#   report-issue.sh "<title>" <body file>
set -euo pipefail
title="$1"
body="$2"
number="$(gh issue list --state open --search "\"$title\" in:title" --json number,title \
  --jq "map(select(.title == \"$title\")) | .[0].number // empty")"
if [ -n "$number" ]; then
  gh issue comment "$number" --body-file "$body"
  echo "commented on #$number"
else
  gh issue create --title "$title" --body-file "$body"
fi
