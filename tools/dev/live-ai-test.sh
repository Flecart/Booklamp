#!/usr/bin/env bash
# Run the live AxonHub instrumented test on the shared emulator. Key comes from ~/.env (AXONHUB_API_KEY), never committed.
set -euo pipefail
cd "$(dirname "$0")/../.."
set -a; source "$HOME/.env"; set +a
exec tools/dev/device.sh gradle :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=dev.flecart.reading.LiveAxonHubTest \
  -Pandroid.testInstrumentationRunnerArguments.axonhubKey="$AXONHUB_API_KEY"
