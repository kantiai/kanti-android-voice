#!/bin/sh
# build.sh OUT_DIR : makes OUT_DIR/capture.jar. Needs ANDROID_HOME, and javac and d8 on the path.
# Then: adb push capture.jar /data/local/tmp/ && adb shell CLASSPATH=/data/local/tmp/capture.jar app_process / Capture /data/local/tmp/out.pcm 20
set -eu
here=$(cd "$(dirname "$0")" && pwd); mkdir -p "$1"; jar="$ANDROID_HOME/platforms/android-36/android.jar"
javac -source 11 -target 11 -nowarn -cp "$jar" -d "$1" "$here/Capture.java"
d8 --release --min-api 31 --lib "$jar" --output "$1/capture.jar" "$1"/Capture*.class
