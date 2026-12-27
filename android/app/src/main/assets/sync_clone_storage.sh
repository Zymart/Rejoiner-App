# Loaded by DeltaCloneStorage and run as one batch. No directory creation.
# A successful comparison leaves the existing inode and modification time alone.
fix_file_access() {
    local dst="$1" owner parent
    case "$dst" in
        /data/media/*)
            # Lower ext4/f2fs behind Android 10 sdcardfs & Android 11-15 FUSE.
            # Match parent dir's owner (fallback 1023:1023 media_rw if root-owned), keep 0664
            # and restore media_rw_data_file SELinux context so Delta NEVER hits EACCES!
            parent="${dst%/*}"
            owner=$(stat -c '%u:%g' "$parent" 2>/dev/null) || owner=""
            case "$owner" in ''|0:0|0:*) owner="1023:1023" ;; esac
            chown "$owner" "$dst" 2>/dev/null || :
            chmod 664 "$dst" 2>/dev/null || :
            chcon u:object_r:media_rw_data_file:s0 "$dst" 2>/dev/null || :
            ;;
        /storage/emulated/*|/sdcard/*)
            chmod 664 "$dst" 2>/dev/null || :
            ;;
        *)
            owner=$(stat -c '%u:%g' "/data/data/$pkg" 2>/dev/null) || owner=""
            if [ -n "$owner" ]; then chown "$owner" "$dst" 2>/dev/null || :; fi
            case "${dst##*/}" in
                license|relife_buang.lua|relife_nousigi.lua|relife_custom.lua) chmod 600 "$dst" 2>/dev/null || : ;;
                *) chmod 644 "$dst" 2>/dev/null || : ;;
            esac
            ;;
    esac
}

replace_if_changed() {
    local src="$1" dst="$2" tmp
    [ -f "$src" ] && [ ! -L "$dst" ] || return 1
    if [ -e "$dst" ]; then
        [ -f "$dst" ] || return 1
        if cmp "$src" "$dst" >/dev/null 2>&1; then
            case "$dst" in /data/media/*) fix_file_access "$dst" ;; esac
            return 0
        fi
    fi
    tmp=$(mktemp "$dst.tmp.XXXXXX" 2>/dev/null) || tmp=""
    if [ -n "$tmp" ] && cat "$src" > "$tmp" 2>/dev/null && cmp "$src" "$tmp" >/dev/null 2>&1; then
        fix_file_access "$tmp"
        if mv -f "$tmp" "$dst" 2>/dev/null && cmp "$src" "$dst" >/dev/null 2>&1; then
            return 0
        fi
    fi
    if [ -n "$tmp" ]; then rm -f "$tmp"; fi
    # Fallback for UGPhone / FUSE / sdcardfs volumes that reject mktemp or temp-file renames
    if [ ! -L "$dst" ] && cat "$src" > "$dst" 2>/dev/null && cmp "$src" "$dst" >/dev/null 2>&1; then
        fix_file_access "$dst"
        return 0
    fi
    return 1
}

loader_filename() {
    case "$1" in
        antilag) printf '%s' '00_relife_antilag.lua' ;;
        *) printf '%s' "relife_$1.lua" ;;
    esac
}

sync_loader() {
    local dir="$1" old id src fname ids="$script_id" sources="$loader"
    [ -d "$dir" ] && [ ! -L "$dir" ] || return 0
    # The host sends matching comma-separated lists of IDs and staged paths.
    # Finish all requested writes before retiring anything from the previous setup.
    while [ -n "$ids" ] || [ -n "$sources" ]; do
        id=${ids%%,*}
        src=${sources%%,*}
        case "$id" in
            antilag|buang|nousigi|bigfroot|hinahub|custom) ;;
            *) echo "script_error:$pkg"; return 0 ;;
        esac
        fname=$(loader_filename "$id")
        if ! replace_if_changed "$src" "$dir/$fname"; then
            echo "script_error:$pkg"
            return 0
        fi
        case "$ids" in *,*) ids=${ids#*,} ;; *) ids="" ;; esac
        case "$sources" in *,*) sources=${sources#*,} ;; *) sources="" ;; esac
    done
    if [ -n "$loader" ]; then echo "script_ok:$pkg"; fi
    # Only remove ReLife's other selections, never the heartbeat or personal scripts.
    for id in selected_script antilag buang nousigi bigfroot hinahub custom; do
        case ",$script_id," in *,"$id",*) continue ;; esac
        old="$dir/$(loader_filename "$id")"
        if [ -f "$old" ] && [ ! -L "$old" ]; then
            rm -f "$old" || echo "script_error:$pkg"
        fi
    done
}

# Some emulated volumes allow creating a file but reject temp-file renames.
# Exclusive creation protects existing files from concurrent writes.
create_private_file() {
    local dst="$1" keyfile="$2"
    [ -s "$keyfile" ] && [ ! -e "$dst" ] && [ ! -L "$dst" ] || return 1
    (umask 077; set -C; cat "$keyfile" > "$dst") 2>/dev/null || return 1
    fix_file_access "$dst"
    [ -s "$dst" ] && cmp "$keyfile" "$dst" >/dev/null 2>&1
}

# The host provides one group of installed, same-signer clones at a time.
# Inspect the entire group first so a later slot can supply the first slot.
# Only paths are held here. File contents never go into shell output.
inspect_family() {
    local inspect_only=1 license_only=1
    while [ "$#" -ge 3 ]; do
        sync_clone "$1" '' '' ''
        shift 3
    done
}

sync_family() {
    local fallback="$1" source_file="" conflict=0
    shift
    if [ "${replace_all:-0}" != 1 ]; then
        inspect_family "$@"
    fi
    if [ "$conflict" = 1 ]; then
        source_file=""
    elif [ -z "$source_file" ]; then
        source_file="$fallback"
    fi
    while [ "$#" -ge 3 ]; do
        sync_clone "$1" "$2" "$source_file" "$3"
        shift 3
    done
}

sync_cache() {
    local cache="$1" tag="$2" dst="$1/license"
    [ -d "$cache" ] && [ ! -L "$cache" ] || return 0
    if [ "${inspect_only:-0}" = 1 ]; then
        [ -f "$dst" ] && [ ! -L "$dst" ] && [ -s "$dst" ] || return 0
        if [ -z "$source_file" ]; then
            source_file="$dst"
        elif ! cmp "$source_file" "$dst" >/dev/null 2>&1; then
            conflict=1
        fi
        return 0
    fi

    echo "cache:$pkg"
    echo "cache_path:$pkg:$tag"
    if [ -L "$dst" ] || { [ -e "$dst" ] && [ ! -f "$dst" ]; }; then
        echo "key_error:$pkg"
        return 0
    fi
    # Only an explicit new submission can replace a nonempty license.
    if [ "${replace_all:-0}" != 1 ] && [ -s "$dst" ]; then
        case "$dst" in /data/media/*) fix_file_access "$dst" ;; esac
        echo "existing_file:$pkg:$tag"
    elif [ "${conflict:-0}" = 1 ]; then
        echo "key_conflict:$pkg"
        echo "conflict_file:$pkg:$tag"
        return 0
    elif [ -z "$keyfile" ]; then
        echo "missing:$pkg"
        echo "missing_file:$pkg:$tag"
        return 0
    elif [ -f "$keyfile" ] && [ ! -L "$keyfile" ] && [ -s "$keyfile" ] &&
         { replace_if_changed "$keyfile" "$dst" || create_private_file "$dst" "$keyfile"; }; then
        echo "delivered:$pkg:$tag"
        echo "verified_file:$pkg:$tag"
    else
        echo "key_error:$pkg"
        return 0
    fi
    echo "licensed:$pkg"
}

sync_clone() {
    local pkg="$1" loader="$2" keyfile="$3" script_id="${4:-}"
    local base="$data_root/$1/files" layout parent dir internal cache auto found=0
    [ -d "$base" ] && [ ! -L "$data_root/$pkg" ] && [ ! -L "$base" ] || return 0
    for layout in gloop gloop/gloop Delta .; do
        parent="$base/$layout"
        [ -d "$parent" ] && [ ! -L "$parent" ] || continue
        if [ "$layout" = gloop/gloop ] && [ -L "$base/gloop" ]; then continue; fi
        if [ "${license_only:-0}" != 1 ]; then
            for auto in "$parent"/[Aa]uto[Ee]xecute; do
                [ -d "$auto" ] || continue
                found=1
                sync_loader "$auto"
            done
        fi
        for dir in "$parent"/[Ee]xternal "$parent"/[Ee]xternals "$parent"/[Ii]nternal "$parent"/[Ii]nternals; do
            [ -d "$dir" ] && [ ! -L "$dir" ] || continue
            # SeaPhone keeps Internals inside external, alongside Autoexecute.
            # The cache may appear before Autoexecute, or vice versa.
            case "${dir##*/}" in
                [Ee]xternal*)
                    for internal in "$dir"/[Ii]nternals "$dir"/[Ii]nternal; do
                        [ -d "$internal" ] && [ ! -L "$internal" ] || continue
                        for cache in "$internal"/[Cc]ache; do
                            sync_cache "$cache" "$layout/${dir##*/}/${internal##*/}/${cache##*/}"
                        done
                    done
                    ;;
            esac
            for cache in "$dir"/[Cc]ache; do
                sync_cache "$cache" "$layout/${dir##*/}/${cache##*/}"
            done
            if [ "${license_only:-0}" = 1 ]; then continue; fi
            case "${dir##*/}" in [Ii]nternal*) continue ;; esac
            for auto in "$dir"/[Aa]uto[Ee]xecute; do
                [ -d "$auto" ] || continue
                found=1
                sync_loader "$auto"
            done
        done
    done
    # Older layouts can have Autoexecute elsewhere under files.
    if [ "${license_only:-0}" != 1 ] && [ "$found" -eq 0 ] && [ "$scan_legacy" = 1 ]; then
        find "$base" -type d -iname autoexecute -print0 2>/dev/null |
        while IFS= read -r -d '' dir; do sync_loader "$dir"; done
    fi
}

# UGPhone and other cloud phones with a top-level shared Delta folder (/sdcard/Delta).
# Never creates missing directories; no-op on SeaPhone/Redfinger/VSPhone where clones
# live under Android/data/<pkg>/files/...
sync_shared_delta() {
    local root="$1" loader="$2" keyfile="$3" script_id="${4:-}"
    local pkg="shared_delta" base parent dir internal cache auto tag
    for base in "$root"/[Dd]elta; do
        [ -d "$base" ] && [ ! -L "$base" ] || continue
        for parent in "$base" "$base/gloop" "$base/gloop/gloop"; do
            [ -d "$parent" ] && [ ! -L "$parent" ] || continue
            if [ "$parent" = "$base/gloop/gloop" ] && [ -L "$base/gloop" ]; then continue; fi
            if [ "${license_only:-0}" != 1 ]; then
                for auto in "$parent"/[Aa]uto[Ee]xecute; do
                    [ -d "$auto" ] && [ ! -L "$auto" ] || continue
                    sync_loader "$auto"
                done
            fi
            for cache in "$parent"/[Cc]ache; do
                [ -d "$cache" ] && [ ! -L "$cache" ] || continue
                tag="Delta/${cache#"$base"/}"
                sync_cache "$cache" "$tag"
            done
            for dir in "$parent"/[Ee]xternal "$parent"/[Ee]xternals "$parent"/[Ii]nternal "$parent"/[Ii]nternals; do
                [ -d "$dir" ] && [ ! -L "$dir" ] || continue
                case "${dir##*/}" in
                    [Ee]xternal*)
                        for internal in "$dir"/[Ii]nternals "$dir"/[Ii]nternal; do
                            [ -d "$internal" ] && [ ! -L "$internal" ] || continue
                            for cache in "$internal"/[Cc]ache; do
                                [ -d "$cache" ] && [ ! -L "$cache" ] || continue
                                tag="Delta/${cache#"$base"/}"
                                sync_cache "$cache" "$tag"
                            done
                        done
                        ;;
                esac
                for cache in "$dir"/[Cc]ache; do
                    [ -d "$cache" ] && [ ! -L "$cache" ] || continue
                    tag="Delta/${cache#"$base"/}"
                    sync_cache "$cache" "$tag"
                done
                if [ "${license_only:-0}" = 1 ]; then continue; fi
                case "${dir##*/}" in [Ii]nternal*) continue ;; esac
                for auto in "$dir"/[Aa]uto[Ee]xecute; do
                    [ -d "$auto" ] && [ ! -L "$auto" ] || continue
                    sync_loader "$auto"
                done
            done
        done
    done
}
