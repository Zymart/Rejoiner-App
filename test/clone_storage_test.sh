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
buang_name=relife_buang.lua
nousigi_name=relife_nousigi.lua
buang="$fixture/buang"
nousigi="$fixture/nousigi"
key="$fixture/key"
echo buang > "$buang"
echo nousigi > "$nousigi"
echo fixture-key-one > "$key"

# Neither clone has run. No error, script, key or folder.
test -z "$(sync_clone "$one" "$buang" "$key" '||' buang)"
test ! -e "$data_root"
mkdir -p "$a/Autoexecute" "$a/Cache"
echo previous > "$a/Autoexecute/relife_selected_script.lua"
echo monitor > "$a/Autoexecute/relife_heartbeat.lua"
echo personal > "$a/Autoexecute/mine.lua"
sync_clone "$one" "$buang" "$key" '||' buang > "$fixture/first"
grep -Fx "delivered:$one:gloop/external/Cache" "$fixture/first"
grep -Fx "licensed:$one" "$fixture/first"
cmp "$buang" "$a/Autoexecute/$buang_name"
cmp "$key" "$a/Cache/license"
test ! -e "$a/Autoexecute/relife_selected_script.lua"
grep -Fx monitor "$a/Autoexecute/relife_heartbeat.lua"
test ! -d "$b"
test ! -d "$data_root/$two"

scan_legacy=0
# Second layout and second clone appear after the first pass.
mkdir -p "$b/Autoexecute" "$c/Autoexecute" "$d/Cache"
sync_clone "$one" "$buang" "$key" '|gloop/external|' buang
sync_clone "$two" "$buang" "$key" '||' buang
cmp "$key" "$d/Cache/license"
test ! -d "$c/Cache"
test ! -d "$d/Autoexecute"
for dir in "$a" "$b" "$c"; do cmp "$buang" "$dir/Autoexecute/$buang_name"; done

# Third clone starts later, creates its nested license cache, then Autoexecute.
three=com.roblox.clienx
e="$data_root/$three/files/gloop/external"
f="$data_root/$three/files/gloop/gloop/external"
mkdir -p "$e/Internals/Cache"
sync_clone "$three" "$buang" "$key" '||' buang > "$fixture/late"
cmp "$key" "$e/Internals/Cache/license"
grep -Fx "delivered:$three:gloop/external/Internals/Cache" "$fixture/late"
test ! -e "$e/Autoexecute"
test ! -e "$e/Cache"
test ! -e "$f"
mkdir -p "$e/Autoexecute" "$f/Autoexecute" "$f/internals/cache" "$f/Cache"
sync_clone "$three" "$buang" "$key" '|gloop/external/Internals/Cache|' buang > "$fixture/new"
grep -Fx "delivered:$three:gloop/gloop/external/internals/cache" "$fixture/new"
cmp "$key" "$f/internals/cache/license"
cmp "$key" "$f/Cache/license"
for dir in "$e" "$f"; do cmp "$buang" "$dir/Autoexecute/$buang_name"; done
rm "$e/Internals/Cache/license" "$f/Autoexecute/$buang_name"
sync_clone "$three" "$buang" "$key" '|gloop/external/Internals/Cache|gloop/gloop/external/internals/cache|' buang
cmp "$key" "$e/Internals/Cache/license"
cmp "$buang" "$f/Autoexecute/$buang_name"

# A per-clone override only rewrites clone two. Delta's own key changes survive checks.
touch -t 200101010101 "$a/Autoexecute/$buang_name"
before=$(stat -c %Y "$a/Autoexecute/$buang_name")
echo manually-updated > "$a/Cache/license"
sync_clone "$one" "$buang" "$key" '|gloop/external|' buang
sync_clone "$two" "$nousigi" "$key" '|gloop/gloop/Externals|' nousigi
test "$before" = "$(stat -c %Y "$a/Autoexecute/$buang_name")"
grep -Fx manually-updated "$a/Cache/license"
cmp "$nousigi" "$c/Autoexecute/$nousigi_name"
cmp "$buang" "$b/Autoexecute/$buang_name"
test ! -e "$c/Autoexecute/$buang_name"
test ! -e "$a/Autoexecute/$nousigi_name"

# A receipt survives a rapid cache reset, but the license must come back.
rm "$d/Cache/license"
sync_clone "$two" "$nousigi" "$key" '|gloop/gloop/Externals/Cache|' nousigi > "$fixture/repaired"
cmp "$key" "$d/Cache/license"
grep -Fx "delivered:$two:gloop/gloop/Externals/Cache" "$fixture/repaired"
: > "$d/Cache/license"
sync_clone "$two" "$nousigi" "$key" '|gloop/gloop/Externals|' nousigi
cmp "$key" "$d/Cache/license"

# One cache is ready and another has just appeared on the same clone.
mkdir -p "$c/Cache" "$c/cache" "$d/Autoexecute" "$data_root/$two/files/gloop/Internals/Cache"
sync_clone "$two" "$nousigi" '' '||' nousigi > "$fixture/mixed"
grep -Fx "missing:$two" "$fixture/mixed"
grep -Fx "licensed:$two" "$fixture/mixed"
test ! -e "$c/Cache/license"
sync_clone "$two" "$nousigi" "$key" '|gloop/gloop/Externals/Cache|' nousigi > "$fixture/both"
for folder in "$c/Cache" "$c/cache" "$d/Cache" "$data_root/$two/files/gloop/Internals/Cache"; do
    cmp "$key" "$folder/license"
done
cmp "$nousigi" "$d/Autoexecute/$nousigi_name"
if grep -E '^(missing|key_error):' "$fixture/both"; then exit 1; fi

# A blocked path must not be hidden by another successful write.
mkdir -p "$data_root/$two/files/Externals/Cache/license"
sync_clone "$two" "$nousigi" "$key" '||' nousigi > "$fixture/blocked"
grep -Fx "key_error:$two" "$fixture/blocked"
rmdir "$data_root/$two/files/Externals/Cache/license"
sync_clone "$two" "$nousigi" "$key" '||' nousigi
cmp "$key" "$data_root/$two/files/Externals/Cache/license"

# Never follow a cache link into an unrelated location.
mkdir -p "$fixture/elsewhere" "$data_root/$one/files/Externals"
if ln -s "$fixture/elsewhere" "$data_root/$one/files/Externals/Cache" 2>/dev/null; then
    sync_clone "$one" "$buang" "$key" '||' buang
    test ! -e "$fixture/elsewhere/license"
fi

# A new shared choice and a replacement dashboard key apply to all ready paths.
echo fixture-key-two > "$key"
for pkg in "$one" "$two" "$three"; do sync_clone "$pkg" "$nousigi" "$key" '||' nousigi; done
for dir in "$a" "$b" "$c"; do cmp "$nousigi" "$dir/Autoexecute/$nousigi_name"; done
cmp "$key" "$a/Cache/license"
cmp "$key" "$d/Cache/license"

cmp "$key" "$e/Internals/Cache/license"
cmp "$key" "$f/internals/cache/license"
for dir in "$a" "$b" "$c" "$d" "$e" "$f"; do test ! -e "$dir/Autoexecute/$buang_name"; done
sync_clone "$one" '' '' '||'
test ! -e "$a/Autoexecute/$nousigi_name"
test ! -e "$b/Autoexecute/$nousigi_name"
grep -Fx personal "$a/Autoexecute/mine.lua"
cmp "$nousigi" "$c/Autoexecute/$nousigi_name"

# The standalone license action runs without setup and never touches loaders.
license_only=1
single="$data_root/$three/files/gloop/gloop/external/internal/cache"
mkdir -p "$single"
sync_clone "$three" '' '' '||' > "$fixture/no-key"
grep -Fx "missing_file:$three:gloop/gloop/external/internal/cache" "$fixture/no-key"
test ! -e "$single/license"
# Simulate a filesystem that denies staging files in Cache.
(
    mktemp() { return 1; }
    sync_clone "$three" '' "$key" '||'
) > "$fixture/direct"
test -f "$single/license"
cmp "$key" "$single/license"
grep -Fx "verified_file:$three:gloop/gloop/external/internal/cache" "$fixture/direct"
grep -Fx "verified_file:$three:gloop/external/Internals/Cache" "$fixture/direct"
if grep -Fq 'fixture-key' "$fixture/direct"; then exit 1; fi
cmp "$nousigi" "$e/Autoexecute/$nousigi_name"
echo refreshed-by-delta > "$single/license"
repair_only=1
sync_clone "$three" '' "$key" '||' > "$fixture/repair"
grep -Fx "existing_file:$three:gloop/gloop/external/internal/cache" "$fixture/repair"
grep -Fx refreshed-by-delta "$single/license"
repair_only=0
# A filename conflict cannot be reported as a verified file.
rm "$single/license"
mkdir "$single/license"
sync_clone "$three" '' "$key" '||' > "$fixture/conflict"
grep -Fx "key_error:$three" "$fixture/conflict"
if grep -Fxq "verified_file:$three:gloop/gloop/external/internal/cache" "$fixture/conflict"; then exit 1; fi
echo 'Clone storage checks passed.'
