#!/usr/bin/env bash
# Run from the repository root. Only test fixtures create directories.
set -euo pipefail
source android/app/src/main/assets/sync_clone_storage.sh
fixture=$(mktemp -d)
trap 'rm -rf -- "$fixture"' EXIT
data_root="$fixture/Android/data"
scan_legacy=1
one=com.roblox.clienv
two=com.roblox.clienw
a="$data_root/$one/files/gloop/external"
b="$data_root/$one/files/gloop/gloop/external"
c="$data_root/$two/files/gloop/external"
d="$data_root/$two/files/gloop/gloop/Externals"
loader_name=relife_selected_script.lua
buang="$fixture/buang"
nousigi="$fixture/nousigi"
key="$fixture/key"
echo buang > "$buang"
echo nousigi > "$nousigi"
echo fixture-key-one > "$key"

# Neither clone has run. No error, script, key or folder.
test -z "$(sync_clone "$one" "$buang" "$key" '||')"
test ! -e "$data_root"
mkdir -p "$a/Autoexecute" "$a/Cache"
echo personal > "$a/Autoexecute/mine.lua"
sync_clone "$one" "$buang" "$key" '||' > "$fixture/first"
grep -Fx "delivered:$one:gloop/external" "$fixture/first"
grep -Fx "licensed:$one" "$fixture/first"
cmp "$buang" "$a/Autoexecute/$loader_name"
cmp "$key" "$a/Cache/license"
test ! -d "$b"
test ! -d "$data_root/$two"

# Second layout and second clone appear after the first pass.
mkdir -p "$b/Autoexecute" "$c/Autoexecute" "$d/Cache"
sync_clone "$one" "$buang" "$key" '|gloop/external|'
sync_clone "$two" "$buang" "$key" '||'
cmp "$key" "$d/Cache/license"
test ! -d "$c/Cache"
test ! -d "$d/Autoexecute"
for dir in "$a" "$b" "$c"; do cmp "$buang" "$dir/Autoexecute/$loader_name"; done

# A per-clone override only rewrites clone two. Delta's own key changes survive checks.
touch -t 200101010101 "$a/Autoexecute/$loader_name"
before=$(stat -c %Y "$a/Autoexecute/$loader_name")
echo manually-updated > "$a/Cache/license"
sync_clone "$one" "$buang" "$key" '|gloop/external|'
sync_clone "$two" "$nousigi" "$key" '|gloop/gloop/Externals|'
test "$before" = "$(stat -c %Y "$a/Autoexecute/$loader_name")"
grep -Fx manually-updated "$a/Cache/license"
cmp "$nousigi" "$c/Autoexecute/$loader_name"
cmp "$buang" "$b/Autoexecute/$loader_name"

# A new shared choice and a replacement dashboard key apply to all ready paths.
echo fixture-key-two > "$key"
for pkg in "$one" "$two"; do sync_clone "$pkg" "$nousigi" "$key" '||'; done
for dir in "$a" "$b" "$c"; do cmp "$nousigi" "$dir/Autoexecute/$loader_name"; done
cmp "$key" "$a/Cache/license"
cmp "$key" "$d/Cache/license"

sync_clone "$one" '' '' '||'
test ! -e "$a/Autoexecute/$loader_name"
test ! -e "$b/Autoexecute/$loader_name"
grep -Fx personal "$a/Autoexecute/mine.lua"
cmp "$nousigi" "$c/Autoexecute/$loader_name"
echo 'Clone storage checks passed.'
