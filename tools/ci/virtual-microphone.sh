#!/usr/bin/env bash
# A speaker that nobody hears and a microphone that hears only it, for what follows on the command line.
# Needs pulseaudio, pulseaudio-utils and libasound2-plugins (Java listens through ALSA).
set -euo pipefail
own="$(mktemp -d)"
chmod 700 "$own"
export XDG_RUNTIME_DIR="$own" PULSE_RUNTIME_PATH="$own" PULSE_STATE_PATH="$own"
unset PULSE_SERVER
pulseaudio --daemonize=yes --exit-idle-time=-1 -n --load=module-native-protocol-unix --load="module-null-sink sink_name=room rate=48000"
trap 'pulseaudio --kill || true' EXIT
pactl set-default-sink room
pactl set-default-source room.monitor
printf '</usr/share/alsa/alsa.conf>\npcm.!default { type pulse }\nctl.!default { type pulse }\n' > "$own/alsa.conf"
ALSA_CONFIG_PATH="$own/alsa.conf" RUSTIFY_VIRTUAL_MICROPHONE=1 "$@"
