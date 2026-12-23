# Loaded by RejoinerEngine. Android 10/11 use the older "set-" command names.
run_window() {
    wm "$@" || cmd window "$@"
}

rotation_policy() {
    sdk="$1"
    rotation="$2"
    accel="$3"
    fixed="$4"
    ignore="$5"
    settings put system accelerometer_rotation 0
    settings put system user_rotation "$rotation"
    if [ "$sdk" -le 30 ]; then
        primary=set-user-rotation
        fallback=user-rotation
        pin=set-fix-to-user-rotation
        pin_fallback=fixed-to-user-rotation
    else
        primary=user-rotation
        fallback=set-user-rotation
        pin=fixed-to-user-rotation
        pin_fallback=set-fix-to-user-rotation
    fi
    run_window "$primary" lock "$rotation" || run_window "$fallback" lock "$rotation"
    run_window "$pin" "$fixed" || run_window "$pin_fallback" "$fixed"
    # A game can request landscape well after its activity has resumed.
    run_window set-ignore-orientation-request "$ignore" || :
    if [ "$accel" = 1 ]; then
        run_window "$primary" free || run_window "$fallback" free
        settings put system accelerometer_rotation 1
    fi
}

lock_portrait() {
    rotation_policy "$1" 0 0 enabled true
}
