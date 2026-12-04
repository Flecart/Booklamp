# Source me: shared environment for builds, adb and the emulator.
export JAVA_HOME=/home/flecart/.asdf/installs/java/openjdk-17
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
export SDKMANAGER_OPTS="-Djava.net.preferIPv4Stack=true"   # IPv6 route to dl.google.com is very slow here
export LOCKDIR="$HOME/.cache/reading-app"
mkdir -p "$LOCKDIR"
