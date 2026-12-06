#!/usr/bin/env bash
# Puts the figures of two load runs side by side, one line for each, in the order of the first run's file.
# usage: scripts/compare-runs.sh <report folder of a run> <report folder of another run>
# A figure that only one of the runs has shows a dash for the other.
set -uo pipefail

if [ $# -ne 2 ]; then echo "usage: scripts/compare-runs.sh <report folder> <report folder>" >&2; exit 2; fi
for folder in "$1" "$2"; do
  if [ ! -f "$folder/figures.txt" ]; then echo "$folder/figures.txt is missing: it is written when a run ends" >&2; exit 1; fi
done

awk -v first="$(basename "$1")" -v second="$(basename "$2")" '
  FNR == NR { a[$1] = $2; order[++count] = $1; next }
  { b[$1] = $2; if (!($1 in a)) order[++count] = $1 }
  END {
    printf "%-28s %24s %24s\n", "figure", first, second
    for (i = 1; i <= count; i++) {
      name = order[i]
      printf "%-28s %24s %24s\n", name, (name in a) ? a[name] : "-", (name in b) ? b[name] : "-"
    }
  }' "$1/figures.txt" "$2/figures.txt"
