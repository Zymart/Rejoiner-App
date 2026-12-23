#!/usr/bin/env bash
set -euo pipefail
source android/app/src/main/assets/rejoiner_rotation.sh

# Simulate Android command families, including pre-12 devices without ignore-orientation-request.
settings() {
    case "$3" in
        user_rotation) selected="$4" ;;
        accelerometer_rotation) automatic="$4" ;;
        *) return 1 ;;
    esac
}

window_command() {
    case "$1" in
        set-user-rotation) [[ "$api" -le 30 ]] || return 1 ;;
        user-rotation) [[ "$api" -gt 30 ]] || return 1 ;;
        set-fix-to-user-rotation) [[ "$api" -le 30 ]] || return 1; pinned="$2"; return 0 ;;
        fixed-to-user-rotation) [[ "$api" -gt 30 ]] || return 1; pinned="$2"; return 0 ;;
        set-ignore-orientation-request) [[ "$api" -gt 30 ]] || return 1; ignored="$2"; return 0 ;;
        *) return 1 ;;
    esac
    lock_mode="$2"
    if [[ "$2" == lock ]]; then angle="$3"; fi
    return 0
}

wm() { [[ "$frontend" == wm ]] && window_command "$@"; }
cmd() { [[ "$1" == window ]] && window_command "${@:2}"; }

for api in 29 30 31 34; do
    for frontend in wm cmd; do
        # Only interrupted upgrades have saved settings. Restore both user modes.
        selected=0 automatic=0 pinned=enabled ignored=false angle=0 lock_mode=lock
        rotation_policy "$api" 3 1 default false
        [[ "$selected:$automatic:$pinned:$ignored:$lock_mode" == '3:1:default:false:free' ]]
        rotation_policy "$api" 1 0 disabled false
        [[ "$selected:$automatic:$pinned:$angle:$lock_mode" == '1:0:disabled:1:lock' ]]
    done
done

host=android/app/src/main/kotlin/com/roblox/cloner
runtime=android/clone-runtime/src/main/java/com/robloxcloner/runtime
if grep -En 'screenOrientation|setRequestedOrientation|updateConfiguration\(|onLandscapeDetected|lock_portrait|putInt\("original_rotation"' \
    android/app/src/main/AndroidManifest.xml "$host"/{AxmlBinaryEditor,RejoinerEngine,RejoinerService}.kt \
    "$runtime"/FloatingWindowController.java android/app/src/main/assets/rejoiner_rotation.sh; then
    echo 'Unexpected orientation override' >&2
    exit 1
fi
echo 'Native orientation and legacy settings restore checks passed.'
