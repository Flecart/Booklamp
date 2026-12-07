#!/usr/bin/env bash
# Serialized access to the shared emulator/phone. Agents must NOT start emulators.
# Usage: tools/dev/device.sh adb <args>            (runs adb under the device lock)
#        tools/dev/device.sh gradle <gradle args>  (e.g. :app:connectedDebugAndroidTest; also takes the build lock)
set -euo pipefail
source "$(dirname "$0")/env.sh"
exec 8>"$LOCKDIR/device.lock"
flock 8
cmd=$1; shift
# 8>&- : children don't inherit the lock fd. Otherwise a daemon they spawn (the adb server, the Gradle
# daemon) keeps holding the lock after this script exits, and every later caller waits forever.
case "$cmd" in
  adb) adb "$@" 8>&- ;;
  gradle) "$(dirname "$0")/build.sh" "$@" 8>&- ;;
  *) echo "unknown: $cmd" >&2; exit 2 ;;
esac
