#!/usr/bin/env bash
# The ONLY sanctioned way to run Gradle (see CLAUDE.md).
#  - one build at a time machine-wide (flock), so parallel agents never spawn parallel JVMs
#  - waits until enough RAM is free (daemons + emulator are already resident, so 1.5 GB headroom suffices)
#  - always uses the single shared daemon (jvmargs from gradle.properties)
# Usage: tools/dev/build.sh [gradle args...]   e.g. tools/dev/build.sh :core:srs:test
# Run from the root of a checkout (main repo or a worktree).
set -euo pipefail
source "$(dirname "$0")/env.sh"
MIN_MB=${MIN_FREE_MB:-1500}
exec 9>"$LOCKDIR/gradle.lock"
echo "[build.sh] waiting for build lock..." >&2
flock 9
while :; do
  avail=$(awk '/MemAvailable/{print int($2/1024)}' /proc/meminfo)
  [ "$avail" -ge "$MIN_MB" ] && break
  echo "[build.sh] only ${avail}MB free (< ${MIN_MB}MB), waiting..." >&2; sleep 10
done
echo "[build.sh] running: gradlew $*" >&2
./gradlew --console=plain "$@"
