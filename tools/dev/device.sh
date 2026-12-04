#!/usr/bin/env bash
# Serialized access to the shared emulator/phone. Agents must NOT start emulators.
# Usage: tools/dev/device.sh adb <args>            (runs adb under the device lock)
#        tools/dev/device.sh gradle <gradle args>  (e.g. :app:connectedDebugAndroidTest; also takes the build lock)
set -euo pipefail
source "$(dirname "$0")/env.sh"
exec 8>"$LOCKDIR/device.lock"
flock 8
cmd=$1; shift
case "$cmd" in
  adb) adb "$@" ;;
  gradle) "$(dirname "$0")/build.sh" "$@" ;;
  *) echo "unknown: $cmd" >&2; exit 2 ;;
esac
