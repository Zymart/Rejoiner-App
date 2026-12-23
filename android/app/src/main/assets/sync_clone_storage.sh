# Loaded by DeltaCloneStorage and run as one batch. No directory creation.
# A successful comparison leaves the existing inode and modification time alone.
replace_if_changed() {
    local src="$1" dst="$2" tmp owner
    [ -f "$src" ] && [ ! -L "$dst" ] || return 1
    if [ -e "$dst" ]; then
        [ -f "$dst" ] || return 1
        cmp "$src" "$dst" >/dev/null 2>&1 && return 0
    fi
    tmp=$(mktemp "$dst.tmp.XXXXXX") || return 1
    if cat "$src" > "$tmp" && cmp "$src" "$tmp" >/dev/null 2>&1; then
        # Some cloud devices use ordinary filesystems instead of emulated
        # storage. Give the clone ownership before restricting its license.
        owner=$(stat -c '%u:%g' "/data/data/$pkg" 2>/dev/null) || owner=""
        if [ -n "$owner" ]; then chown "$owner" "$tmp" 2>/dev/null || :; fi
        if [ "${dst##*/}" = license ]; then
            chmod 600 "$tmp" 2>/dev/null || :
        else
            chmod 644 "$tmp" 2>/dev/null || :
        fi
        if mv -f "$tmp" "$dst" && cmp "$src" "$dst" >/dev/null 2>&1; then
            return 0
        fi
    fi
    rm -f "$tmp"
    return 1
}

sync_loader() {
    local dir="$1" dst="" old id
    [ -d "$dir" ] && [ ! -L "$dir" ] || return 0
    if [ -n "$loader" ]; then
        case "$script_id" in
            buang|nousigi|bigfroot|hinahub) dst="$dir/relife_$script_id.lua" ;;
            *) echo "script_error:$pkg"; return 0 ;;
        esac
        # Install first. A failed update must not remove the previous selection.
        if ! replace_if_changed "$loader" "$dst"; then
            echo "script_error:$pkg"
            return 0
        fi
        echo "script_ok:$pkg"
    fi
    # Only remove ReLife's other selections, never the heartbeat or personal scripts.
    for id in selected_script buang nousigi bigfroot hinahub; do
        old="$dir/relife_$id.lua"
        if [ "$old" != "$dst" ] && [ -f "$old" ] && [ ! -L "$old" ]; then
            rm -f "$old" || echo "script_error:$pkg"
        fi
    done
}

# Some emulated volumes allow creating a file but reject temp-file renames.
# Exclusive creation protects existing files from concurrent writes.
create_private_file() {
    local dst="$1" keyfile="$2" owner
    [ -s "$keyfile" ] && [ ! -e "$dst" ] && [ ! -L "$dst" ] || return 1
    (umask 077; set -C; cat "$keyfile" > "$dst") 2>/dev/null || return 1
    owner=$(stat -c '%u:%g' "/data/data/$pkg" 2>/dev/null) || owner=""
    if [ -n "$owner" ]; then chown "$owner" "$dst" 2>/dev/null || :; fi
    [ -s "$dst" ] && cmp "$keyfile" "$dst" >/dev/null 2>&1
}

# A user-imported file is used only in existing Buang workspaces.
sync_buang() {
    local dir="$1" workspace folder dst
    [ -n "${buang_source:-}" ] && [ -f "$buang_source" ] && [ ! -L "$buang_source" ] || return 0
    case "${buang_targets:-}" in *"|$pkg|"*) ;; *) return 0 ;; esac
    for workspace in "$dir"/[Ww]orkspace; do
        [ -d "$workspace" ] && [ ! -L "$workspace" ] || continue
        for folder in "$workspace"/[Bb]uang; do
            [ -d "$folder" ] && [ ! -L "$folder" ] || continue
            dst="$folder/10611639_key.json"
            if [ -L "$dst" ] || { [ -e "$dst" ] && [ ! -f "$dst" ]; }; then
                echo "buang_error:$pkg"
            elif [ -f "$dst" ]; then
                echo "buang_kept:$pkg"
            elif create_private_file "$dst" "$buang_source"; then
                echo "buang_added:$pkg"
            else
                echo "buang_error:$pkg"
            fi
        done
    done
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
        for dir in "$parent"/[Ee]xternal "$parent"/[Ee]xternals "$parent"/[Ii]nternal "$parent"/[Ii]nternals; do
            [ -d "$dir" ] && [ ! -L "$dir" ] || continue
            if [ "$script_id" = buang ] && [ "${license_only:-0}" != 1 ]; then
                case "${dir##*/}" in [Ee]xternal*) sync_buang "$dir" ;; esac
            fi
            if [ "${buang_only:-0}" = 1 ]; then continue; fi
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
    if [ "$found" -eq 0 ] && [ "$scan_legacy" = 1 ]; then
        find "$base" -type d -iname autoexecute -print0 2>/dev/null |
        while IFS= read -r -d '' dir; do sync_loader "$dir"; done
    fi
}
