#!/usr/bin/env bash
#
# Issue #3676: stage the first-attempt evidence of Playwright tests so a green
# run (failed first attempt, passing retry) still uploads it. With
# `trace: 'retain-on-first-failure'` a failed first attempt leaves
# test-results/<test>/{trace.zip,error-context.md,test-failed-*.png}; the retry
# writes to a sibling `<test>-retry1/`, and passing tests write no trace.
#
# Usage (from frontend/): bash ../.github/scripts/stage-flaky-traces.sh [dest] [max_mb]
#
# Copies those files into <dest> (default flaky-traces/) keeping the per-test
# directory. If the traces would exceed <max_mb> (default 150) the zips are
# dropped and only the small error-context/screenshots are kept, with a
# warning. Always exits 0: it is diagnostics and must never fail a job.
set -uo pipefail

src="test-results"
dest="${1:-flaky-traces}"
max_mb="${2:-150}"

rm -rf "$dest"
[ -d "$src" ] || { echo "no $src; nothing to stage"; exit 0; }

mkdir -p "$dest"
total_kb=0
while IFS= read -r -d '' f; do
  rel="${f#"$src"/}"
  mkdir -p "$dest/$(dirname "$rel")"
  cp "$f" "$dest/$rel"
done < <(find "$src" -type f \( -name 'error-context.md' -o -name 'test-failed-*.png' \) -print0)

while IFS= read -r -d '' f; do
  size_kb=$(( ($(stat -c %s "$f") + 1023) / 1024 ))
  total_kb=$(( total_kb + size_kb ))
  if [ "$total_kb" -gt $(( max_mb * 1024 )) ]; then
    echo "::warning::flaky traces exceed ${max_mb} MB; skipping $f"
    continue
  fi
  rel="${f#"$src"/}"
  mkdir -p "$dest/$(dirname "$rel")"
  cp "$f" "$dest/$rel"
done < <(find "$src" -type f -name 'trace.zip' -print0)

n=$(find "$dest" -type f | wc -l)
echo "staged $n file(s) (~$(( total_kb / 1024 )) MB of traces) in $dest"
exit 0
