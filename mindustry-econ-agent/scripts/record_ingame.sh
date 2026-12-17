#!/usr/bin/env bash
# Records the agent playing inside the REAL Mindustry desktop client (software OpenGL under Xvfb), using the
# opt-in autoplay hook in econ.mod.AutoPlay. Needs: Xvfb, ffmpeg, Mesa/llvmpipe, JDK 17+, python3, gradle.
#
#   scripts/record_ingame.sh <map> <game seconds> <out.mp4> [extra -D options...]
#   scripts/record_ingame.sh serpulo/frontier 1800 results/ingame-frontier.mp4
#
# The game is stepped by a fixed number of ticks per rendered frame (see AutoPlay), so the speed of the software
# renderer does not matter; every frame is read back from the GL back buffer and piped to ffmpeg.
set -euo pipefail
MAP="${1:?map, e.g. serpulo/frontier}"; SECONDS_="${2:?game seconds}"; OUT="$(realpath -m "${3:?output mp4}")"; shift 3 || true
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${WORK:-$(mktemp -d)}"; VERSION="${MINDUSTRY_VERSION:-v160.8}"; DISPLAY_NUM="${DISPLAY_NUM:-99}"
mkdir -p "$WORK/data/Mindustry/mods" "$WORK/home"
[ -f "$WORK/Mindustry.jar" ] || curl -fL -o "$WORK/Mindustry.jar" "https://github.com/Anuken/Mindustry/releases/download/${VERSION}/Mindustry.jar"
(cd "$ROOT" && gradle --offline -q :mod:modJar) && cp "$ROOT/mod/build/libs/economy-agent.jar" "$WORK/data/Mindustry/mods/"
Xvfb ":$DISPLAY_NUM" -screen 0 1280x720x24 -nolisten tcp >/dev/null 2>&1 & XVFB=$!
trap 'kill $XVFB 2>/dev/null || true' EXIT
sleep 2
DISPLAY=":$DISPLAY_NUM" HOME="$WORK/home" XDG_DATA_HOME="$WORK/data" LIBGL_ALWAYS_SOFTWARE=1 \
  java -Xmx2g -Decon.autoplay="$MAP" -Decon.seconds="$SECONDS_" -Decon.out="$OUT" "$@" -jar "$WORK/Mindustry.jar" > "$WORK/client.log" 2>&1 &
CLIENT=$!
sleep 28; python3 "$ROOT/scripts/warp_pointer.py" ":$DISPLAY_NUM" 1200 90 || true     # park the pointer on the minimap: no hover tooltip in the footage
wait $CLIENT || true
grep -a "autoplay" "$WORK/client.log" | sed 's/\x1b\[[0-9;]*m//g' | grep -v "autoplay event" | tail -6
