#!/usr/bin/env bash
# Installs each release in TAGS (the last one if empty; "here" is the package in here/) on an emulator of IMAGE and opens it. Fails if one closes by itself.
set -uo pipefail
bin=$ANDROID_HOME/cmdline-tools/latest/bin
# The two tools do not agree on where the devices are unless they are told.
export ANDROID_AVD_HOME=$PWD/build/avd
mkdir -p launch "$ANDROID_AVD_HOME"
[ -n "${TAGS:-}" ] || TAGS=$(gh release view --json tagName --jq .tagName)

yes | "$bin/sdkmanager" --licenses >/dev/null 2>&1
"$bin/sdkmanager" --install emulator platform-tools "$IMAGE" >/dev/null || exit 1
echo no | "$bin/avdmanager" create avd -n launch -k "$IMAGE" -d pixel_5 --force || exit 1
"$ANDROID_HOME/emulator/emulator" -avd launch -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 3072 >launch/emulator.txt 2>&1 &
emulator=$!
sleep 15
kill -0 $emulator || { cat launch/emulator.txt; exit 1; }
adb=$ANDROID_HOME/platform-tools/adb
timeout 600 "$adb" wait-for-device || exit 1
for _ in $(seq 120); do [ "$("$adb" shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 5; done
sleep 20

bad=0
# Whether it is still there after a while, and what it said if it is not.
look() {
    sleep "$2"
    "$adb" exec-out screencap -p >"launch/$1.png"
    if [ -z "$("$adb" shell pidof $app)" ] || "$adb" logcat -b crash -d | grep -q "$app"; then
        echo "::error::$1: it closed"
        bad=1
        "$adb" logcat -b crash -d | tee "launch/$1-crash.txt" | head -60
        "$adb" logcat -d >"launch/$1-log.txt"
    else
        echo "$1: fine"
    fi
}
for tag in $TAGS; do
    rm -rf apk
    app=com.varuna.rustify
    if [ "$tag" = here ]; then
        app=$app.bench
        cp -r here apk || exit 1
    else
        gh release download "$tag" -p '*android-x86_64.apk' -D apk || exit 1
    fi
    "$adb" uninstall $app >/dev/null 2>&1
    "$adb" logcat -b all -c
    "$adb" install -r apk/*.apk || { bad=1; continue; }
    "$adb" shell am start -W -n $app/com.varuna.rustify.MainActivity
    look "$tag-first" 45
    "$adb" shell am force-stop $app
    "$adb" shell am start -W -n $app/com.varuna.rustify.MainActivity
    look "$tag-again" 30
    # Without an interface, as a headset's button starts it.
    "$adb" shell am force-stop $app
    "$adb" shell am start -W -n $app/com.varuna.rustify.MainActivity >/dev/null
    "$adb" shell input keyevent KEYCODE_HOME
    "$adb" shell cmd media_session dispatch play >/dev/null 2>&1 || "$adb" shell input keyevent KEYCODE_MEDIA_PLAY
    look "$tag-behind" 20
done
exit $bad
