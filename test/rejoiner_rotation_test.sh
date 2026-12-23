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
        selected=1 automatic=1 pinned=default ignored=false angle=1 lock_mode=free
        lock_portrait "$api"
        [[ "$selected:$automatic:$pinned:$angle:$lock_mode" == '0:0:enabled:0:lock' ]]
        if [[ "$api" -gt 30 ]]; then [[ "$ignored" == true ]]; fi

        # A late game request must not release the lock. Also exercise reapplication.
        if [[ "$pinned" != enabled && "$ignored" != true ]]; then angle=1; fi
        [[ "$angle" == 0 ]]
        angle=1 pinned=disabled ignored=false
        lock_portrait "$api"
        [[ "$angle:$pinned" == '0:enabled' ]]
        rotation_policy "$api" 3 1 default false
        [[ "$selected:$automatic:$pinned:$ignored:$lock_mode" == '3:1:default:false:free' ]]
    done
done
echo 'Portrait activation, recovery and restore commands passed.'
