#!/usr/bin/env bash
# Orchestrator only: create (once) and start the single shared headless emulator.
set -euo pipefail
source "$(dirname "$0")/env.sh"
AVD=reading35
if ! avdmanager list avd -c | grep -qx "$AVD"; then
  echo no | avdmanager create avd -n "$AVD" -k "system-images;android-35;google_apis;x86_64" -d pixel_6
fi
if adb devices | grep -q '^emulator-'; then echo "emulator already running"; exit 0; fi
# /dev/kvm needs the kvm group; sg applies it without re-login
sg kvm -c "nohup $ANDROID_HOME/emulator/emulator -avd $AVD -memory 2048 -cores 4 -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect > $LOCKDIR/emulator.log 2>&1 &"
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 3; done
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
echo "emulator ready"
