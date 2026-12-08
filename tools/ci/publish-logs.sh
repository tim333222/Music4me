#!/usr/bin/env bash
# Pushes this run's logs to the 'ci-logs' branch so they can be read without the Actions log storage.
# Uses the workflow's own GITHUB_TOKEN; pushes made with it do not trigger new workflow runs.
set -u
out=$(mktemp -d)
for f in ci-*.log ci-versions.txt ci-lint.txt; do [ -f "$f" ] && tail -c 3000000 "$f" > "$out/$f"; done
mkdir -p "$out/test-results"
[ -d app/schemas ] && cp -r app/schemas "$out/room-schemas"
[ -d app/build/screenshots ] && cp -r app/build/screenshots "$out/screens"   # pictures of the main screens   # generated Room schemas, to be committed for migrations
find . -path '*/build/test-results/*' -name '*.xml' -exec cp {} "$out/test-results/" \; 2>/dev/null
{ echo "run_id=$GITHUB_RUN_ID"; echo "sha=$GITHUB_SHA"; echo "job_status=${JOB_STATUS:-unknown}"; date -u +"time=%Y-%m-%dT%H:%M:%SZ"; } > "$out/STATUS.txt"
cd "$out" && git init -q && git checkout -q -b ci-logs && git add -A \
  && git -c user.name=ci -c user.email=ci@users.noreply.github.com commit -qm "CI logs for run $GITHUB_RUN_ID" \
  && git push -qf "https://x-access-token:${GITHUB_TOKEN}@github.com/${GITHUB_REPOSITORY}.git" ci-logs
