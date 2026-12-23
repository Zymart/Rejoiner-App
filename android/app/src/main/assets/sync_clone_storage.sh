# Loaded by DeltaCloneStorage and run as one batch. No directory creation.
# A successful comparison leaves the existing inode and modification time alone.
replace_if_changed() {
    local src="$1" dst="$2" tmp owner
    [ -f "$src" ] && [ ! -L "$dst" ] || return 1
    if [ -e "$dst" ]; then
        [ -f "$dst" ] || return 1
        cmp -s "$src" "$dst" && return 0
    fi
    tmp=$(mktemp "$dst.tmp.XXXXXX") || return 1
    if cat "$src" > "$tmp" && cmp -s "$src" "$tmp"; then
        # Some cloud devices use ordinary filesystems instead of emulated
        # storage. Give the clone ownership before restricting its license.
        owner=$(stat -c '%u:%g' "/data/data/$pkg" 2>/dev/null) || owner=""
        if [ -n "$owner" ]; then chown "$owner" "$tmp" 2>/dev/null || :; fi
        if [ "${dst##*/}" = license ]; then
            chmod 600 "$tmp" 2>/dev/null || :
        else
            chmod 644 "$tmp" 2>/dev/null || :
        fi
        if mv -f "$tmp" "$dst" && cmp -s "$src" "$dst"; then
            return 0
        fi
    fi
    rm -f "$tmp"
    return 1
}

sync_loader() {
    local dir="$1" dst="$1/relife_selected_script.lua"
    [ -d "$dir" ] && [ ! -L "$dir" ] || return 0
    if [ -z "$loader" ]; then
        if [ -e "$dst" ]; then
            rm -f "$dst" || echo "script_error:$pkg"
        fi
    elif replace_if_changed "$loader" "$dst"; then
        echo "script_ok:$pkg"
    else
        echo "script_error:$pkg"
    fi
}

sync_cache() {
    local cache="$1" tag="$2" dst="$1/license" size
    [ -d "$cache" ] && [ ! -L "$cache" ] || return 0
    echo "cache:$pkg"
    if [ -L "$dst" ]; then
        echo "key_error:$pkg"
        return 0
    fi
    # Delta may consume, replace or expire a key. Deliver a submission only once per cache.
    if [ -n "$keyfile" ]; then
        case "$receipts" in
            *"|$tag|"*) echo "delivered:$pkg:$tag" ;;
            *)
                if replace_if_changed "$keyfile" "$dst"; then
                    echo "delivered:$pkg:$tag"
                else
                    echo "key_error:$pkg"
                fi
                ;;
        esac
    fi
    if [ -f "$dst" ]; then
        size=$(stat -c %s "$dst" 2>/dev/null) || size=0
        if [ "$size" -gt 8 ]; then echo "licensed:$pkg"; fi
    fi
}

sync_clone() {
    local pkg="$1" loader="$2" keyfile="$3" receipts="$4"
    local base="$data_root/$1/files" layout ext dir cache auto found=0
    [ -d "$base" ] && [ ! -L "$data_root/$pkg" ] && [ ! -L "$base" ] || return 0
    for layout in gloop gloop/gloop; do
        [ ! -L "$base/gloop" ] && [ ! -L "$base/$layout" ] || continue
        for dir in "$base/$layout"/[Ee]xternal "$base/$layout"/[Ee]xternals; do
            ext=${dir##*/}
            [ -d "$dir" ] && [ ! -L "$dir" ] || continue
            for auto in "$dir"/[Aa]uto[Ee]xecute; do
                [ -d "$auto" ] || continue
                found=1
                sync_loader "$auto"
            done
            cache="$dir/Cache"
            if [ ! -d "$cache" ]; then cache="$dir/cache"; fi
            sync_cache "$cache" "$layout/$ext"
        done
    done
    # Older layouts can have Autoexecute elsewhere under files.
    if [ "$found" -eq 0 ] && [ "$scan_legacy" = 1 ]; then
        find "$base" -type d -iname autoexecute -print0 2>/dev/null |
        while IFS= read -r -d '' dir; do sync_loader "$dir"; done
    fi
}
