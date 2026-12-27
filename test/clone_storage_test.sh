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
test -z "$(sync_clone "$one" "$buang" "$key" buang)"
test ! -e "$data_root"
mkdir -p "$a/Autoexecute" "$a/Cache"
echo previous > "$a/Autoexecute/relife_selected_script.lua"
echo monitor > "$a/Autoexecute/relife_heartbeat.lua"
echo personal > "$a/Autoexecute/mine.lua"
sync_clone "$one" "$buang" "$key" buang > "$fixture/first"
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
sync_clone "$one" "$buang" "$key" buang
sync_clone "$two" "$buang" "$key" buang
cmp "$key" "$d/Cache/license"
test ! -d "$c/Cache"
test ! -d "$d/Autoexecute"
for dir in "$a" "$b" "$c"; do cmp "$buang" "$dir/Autoexecute/$buang_name"; done

# Third clone starts later, creates its nested license cache, then Autoexecute.
three=com.roblox.clienx
e="$data_root/$three/files/gloop/external"
f="$data_root/$three/files/gloop/gloop/external"
mkdir -p "$e/Internals/Cache"
sync_clone "$three" "$buang" "$key" buang > "$fixture/late"
cmp "$key" "$e/Internals/Cache/license"
grep -Fx "delivered:$three:gloop/external/Internals/Cache" "$fixture/late"
test ! -e "$e/Autoexecute"
test ! -e "$e/Cache"
test ! -e "$f"
mkdir -p "$e/Autoexecute" "$f/Autoexecute" "$f/internals/cache" "$f/Cache"
sync_clone "$three" "$buang" "$key" buang > "$fixture/new"
grep -Fx "delivered:$three:gloop/gloop/external/internals/cache" "$fixture/new"
cmp "$key" "$f/internals/cache/license"
cmp "$key" "$f/Cache/license"
for dir in "$e" "$f"; do cmp "$buang" "$dir/Autoexecute/$buang_name"; done
rm "$e/Internals/Cache/license" "$f/Autoexecute/$buang_name"
sync_clone "$three" "$buang" "$key" buang
cmp "$key" "$e/Internals/Cache/license"
cmp "$buang" "$f/Autoexecute/$buang_name"

# A per-clone override only rewrites clone two. Delta's own key changes survive checks.
touch -t 200101010101 "$a/Autoexecute/$buang_name"
before=$(stat -c %Y "$a/Autoexecute/$buang_name")
echo manually-updated > "$a/Cache/license"
sync_clone "$one" "$buang" "$key" buang
sync_clone "$two" "$nousigi" "$key" nousigi
test "$before" = "$(stat -c %Y "$a/Autoexecute/$buang_name")"
grep -Fx manually-updated "$a/Cache/license"
cmp "$nousigi" "$c/Autoexecute/$nousigi_name"
cmp "$buang" "$b/Autoexecute/$buang_name"
test ! -e "$c/Autoexecute/$buang_name"
test ! -e "$a/Autoexecute/$nousigi_name"

# A rapid cache reset must restore the missing license.
rm "$d/Cache/license"
sync_clone "$two" "$nousigi" "$key" nousigi > "$fixture/repaired"
cmp "$key" "$d/Cache/license"
grep -Fx "delivered:$two:gloop/gloop/Externals/Cache" "$fixture/repaired"
: > "$d/Cache/license"
sync_clone "$two" "$nousigi" "$key" nousigi
cmp "$key" "$d/Cache/license"

# One cache is ready and another has just appeared on the same clone.
mkdir -p "$c/Cache" "$c/cache" "$d/Autoexecute" "$data_root/$two/files/gloop/Internals/Cache"
sync_clone "$two" "$nousigi" '' nousigi > "$fixture/mixed"
grep -Fx "missing:$two" "$fixture/mixed"
grep -Fx "licensed:$two" "$fixture/mixed"
test ! -e "$c/Cache/license"
sync_clone "$two" "$nousigi" "$key" nousigi > "$fixture/both"
for folder in "$c/Cache" "$c/cache" "$d/Cache" "$data_root/$two/files/gloop/Internals/Cache"; do
    cmp "$key" "$folder/license"
done
cmp "$nousigi" "$d/Autoexecute/$nousigi_name"
if grep -E '^(missing|key_error):' "$fixture/both"; then exit 1; fi

# A blocked path must not be hidden by another successful write.
mkdir -p "$data_root/$two/files/Externals/Cache/license"
sync_clone "$two" "$nousigi" "$key" nousigi > "$fixture/blocked"
grep -Fx "key_error:$two" "$fixture/blocked"
rmdir "$data_root/$two/files/Externals/Cache/license"
sync_clone "$two" "$nousigi" "$key" nousigi
cmp "$key" "$data_root/$two/files/Externals/Cache/license"

# Never follow a cache link into an unrelated location.
mkdir -p "$fixture/elsewhere" "$data_root/$one/files/Externals"
if ln -s "$fixture/elsewhere" "$data_root/$one/files/Externals/Cache" 2>/dev/null; then
    sync_clone "$one" "$buang" "$key" buang
    test ! -e "$fixture/elsewhere/license"
fi

# A new shared choice and a replacement dashboard key apply to all ready paths.
replace_all=1
echo fixture-key-two > "$key"
for pkg in "$one" "$two" "$three"; do sync_clone "$pkg" "$nousigi" "$key" nousigi; done
for dir in "$a" "$b" "$c"; do cmp "$nousigi" "$dir/Autoexecute/$nousigi_name"; done
cmp "$key" "$a/Cache/license"
cmp "$key" "$d/Cache/license"

cmp "$key" "$e/Internals/Cache/license"
cmp "$key" "$f/internals/cache/license"
for dir in "$a" "$b" "$c" "$d" "$e" "$f"; do test ! -e "$dir/Autoexecute/$buang_name"; done
sync_clone "$one" '' ''
test ! -e "$a/Autoexecute/$nousigi_name"
test ! -e "$b/Autoexecute/$nousigi_name"
grep -Fx personal "$a/Autoexecute/mine.lua"
cmp "$nousigi" "$c/Autoexecute/$nousigi_name"

# The standalone license action runs without setup and never touches loaders.
license_only=1
single="$data_root/$three/files/gloop/gloop/external/internal/cache"
mkdir -p "$single"
sync_clone "$three" '' '' > "$fixture/no-key"
grep -Fx "missing_file:$three:gloop/gloop/external/internal/cache" "$fixture/no-key"
test ! -e "$single/license"
# Simulate a filesystem that denies staging files in Cache.
(
    mktemp() { return 1; }
    sync_clone "$three" '' "$key"
) > "$fixture/direct"
test -f "$single/license"
cmp "$key" "$single/license"
grep -Fx "verified_file:$three:gloop/gloop/external/internal/cache" "$fixture/direct"
grep -Fx "verified_file:$three:gloop/external/Internals/Cache" "$fixture/direct"
if grep -Fq 'fixture-key' "$fixture/direct"; then exit 1; fi
cmp "$nousigi" "$e/Autoexecute/$nousigi_name"
echo refreshed-by-delta > "$single/license"
replace_all=0
sync_clone "$three" '' "$key" > "$fixture/repair"
grep -Fx "existing_file:$three:gloop/gloop/external/internal/cache" "$fixture/repair"
grep -Fx refreshed-by-delta "$single/license"
replace_all=1
# A filename conflict cannot be reported as a verified file.
rm "$single/license"
mkdir "$single/license"
sync_clone "$three" '' "$key" > "$fixture/conflict"
grep -Fx "key_error:$three" "$fixture/conflict"
if grep -Fxq "verified_file:$three:gloop/gloop/external/internal/cache" "$fixture/conflict"; then exit 1; fi

# Use a separate phone fixture with no ReLife key and a manually configured
# license in just one clone. The source can be any slot, including the last.
data_root="$fixture/other-phone/Android/data"
p="$data_root/$one/files/gloop/external/Internals/Cache"
q="$data_root/$two/files/gloop/gloop/external/Internals/Cache"
r="$data_root/$three/files/gloop/external/internal/cache"
mkdir -p "$p" "$q"
printf '%s' 'fixture-manual-license' > "$p/license"
printf '%s' 'not a key' > "$q/data"
license_only=0
replace_all=0
sync_family '' "$two" '' '' "$three" '' '' "$one" '' '' > "$fixture/shared"
cmp "$p/license" "$q/license"
grep -Fx "verified_file:$two:gloop/gloop/external/Internals/Cache" "$fixture/shared"
grep -Fx 'not a key' "$q/data"
test ! -d "$r"
if grep -q 'fixture-manual-license' "$fixture/shared"; then exit 1; fi

# A later cache appears and the same scan fills it without Setup.
mkdir -p "$r"
: > "$r/license"
sync_family '' "$one" '' '' "$two" '' '' "$three" '' '' > "$fixture/later"
cmp "$p/license" "$r/license"

# All covered, including a different local license. No replacement or timestamp changes.
printf '%s' 'different-license' > "$r/license"
touch -t 200101010101 "$p/license" "$q/license" "$r/license"
stamp=$(stat -c %Y "$r/license")
license_only=1
sync_family "$key" "$one" '' '' "$two" '' '' "$three" '' '' > "$fixture/complete"
test "$(grep -c '^existing_file:' "$fixture/complete")" = 3
if grep -Eq '^(delivered|key_conflict|missing|key_error):' "$fixture/complete"; then exit 1; fi
for file in "$p/license" "$q/license" "$r/license"; do test "$(stat -c %Y "$file")" = "$stamp"; done
grep -Fx 'different-license' "$r/license"

# Do not guess between different sources, and never share between groups.
rm "$q/license"
sync_family '' "$two" '' '' "$one" '' '' "$three" '' '' > "$fixture/disagree"
grep -Fx "key_conflict:$two" "$fixture/disagree"
test ! -e "$q/license"
sync_family '' "$one" '' '' "$three" '' '' > /dev/null
sync_family '' "$two" '' '' > "$fixture/isolated"
grep -Fx "missing:$two" "$fixture/isolated"
test ! -e "$q/license"
sync_family "$key" "$two" '' '' > /dev/null
cmp "$key" "$q/license"

# Only a new explicit key replaces all existing license files.
replace_all=1
sync_family "$key" "$two" '' '' "$three" '' '' "$one" '' '' > "$fixture/applied"
for file in "$p/license" "$q/license" "$r/license"; do cmp "$key" "$file"; done

# Simulate every supported slot. Only slot 7 has the license at first.
data_root="$fixture/nine/Android/data"
replace_all=0
set --
for suffix in v w x y z u q r s; do
    pkg="com.roblox.clien$suffix"
    cache="$data_root/$pkg/files/gloop/external/Internals/Cache"
    mkdir -p "$cache"
    echo keep > "$cache/data"
    if [ "$suffix" = q ]; then printf '%s' 'manual-slot-seven' > "$cache/license"; fi
    set -- "$@" "$pkg" '' ''
done
sync_family '' "$@" > "$fixture/nine-first"
test "$(grep -c '^verified_file:' "$fixture/nine-first")" = 8
test "$(grep -c '^existing_file:' "$fixture/nine-first")" = 1
sync_family '' "$@" > "$fixture/nine-next"
test "$(grep -c '^existing_file:' "$fixture/nine-next")" = 9
if grep -Eq '^(delivered|missing|key_error|key_conflict):|manual-slot-seven' "$fixture/nine-next"; then exit 1; fi
for cache in "$data_root"/*/files/gloop/external/Internals/Cache; do
    cmp "$data_root/com.roblox.clienq/files/gloop/external/Internals/Cache/license" "$cache/license"
    grep -Fxq keep "$cache/data"
done
echo 'Nine slots passed, 8 files filled on first pass and 0 rewritten on second pass.'

# Run the production loader builder with synthetic keys. No shared Delta directory.
javac -d "$fixture" android/app/src/main/java/com/roblox/cloner/ScriptLoader.java test/ScriptLoaderTest.java
java -cp "$fixture" ScriptLoaderTest "$fixture"
data_root="$fixture/keyed/Android/data"
license_only=0
scan_legacy=1
replace_all=0
v="$data_root/$one/files/gloop/external"
w="$data_root/$two/files/gloop/external"
ww="$data_root/$two/files/gloop/gloop/external"
mkdir -p "$v/Autoexecute" "$v/Internals/Cache"
printf '%s' 'test-delta' > "$v/Internals/Cache/license"
bk="$fixture/buang-keyed"
nk="$fixture/nousigi-keyed"
sync_family '' "$one" "$bk" buang "$two" "$bk" buang > "$fixture/keylog"
test ! -e "$data_root/$two"
cmp "$bk" "$v/Autoexecute/$buang_name"
mkdir -p "$w/Autoexecute" "$ww/Autoexecute" "$ww/Internals/Cache"
sync_family '' "$one" "$bk" buang "$two" "$bk" buang >> "$fixture/keylog"
cmp "$v/Internals/Cache/license" "$ww/Internals/Cache/license"
for dir in "$w" "$ww"; do cmp "$bk" "$dir/Autoexecute/$buang_name"; done
touch -t 200101010101 "$v/Autoexecute/$buang_name"
before=$(stat -c %Y "$v/Autoexecute/$buang_name")
sync_family '' "$one" "$bk" buang "$two" "$nk" nousigi >> "$fixture/keylog"
for dir in "$w" "$ww"; do
    cmp "$nk" "$dir/Autoexecute/$nousigi_name"
    test ! -e "$dir/Autoexecute/$buang_name"
    test ! -e "$dir/Workspace"
done
test "$before" = "$(stat -c %Y "$v/Autoexecute/$buang_name")"
cmp "$bk" "$v/Autoexecute/$buang_name"
sync_family '' "$one" "$buang" buang "$two" "$nk" nousigi >> "$fixture/keylog"
cmp "$buang" "$v/Autoexecute/$buang_name"
cmp "$nk" "$ww/Autoexecute/$nousigi_name"

# Both selections must coexist in each existing layout, with their own keys.
sync_family '' "$one" "$nk,$bk" nousigi,buang "$two" "$nk,$bk" nousigi,buang >> "$fixture/keylog"
for dir in "$v" "$w" "$ww"; do
    cmp "$nk" "$dir/Autoexecute/$nousigi_name"
    cmp "$bk" "$dir/Autoexecute/$buang_name"
    touch -t 200101010101 "$dir/Autoexecute/$buang_name"
    echo personal > "$dir/Autoexecute/personal.lua"
    echo monitor > "$dir/Autoexecute/relife_heartbeat.lua"
done
# A failed second write must not clean up the last working selection.
sync_clone "$one" "$bk,$fixture/missing" '' buang,hinahub > "$fixture/failed"
grep -Fxq "script_error:$one" "$fixture/failed"
cmp "$nk" "$v/Autoexecute/$nousigi_name"
# Only slot two drops Nousigi. On the next shared save, slot one drops it too.
sync_family '' "$one" "$bk,$nk" buang,nousigi "$two" "$bk" buang >> "$fixture/keylog"
cmp "$nk" "$v/Autoexecute/$nousigi_name"
for dir in "$w" "$ww"; do test ! -e "$dir/Autoexecute/$nousigi_name"; done
sync_family '' "$one" "$bk" buang "$two" "$bk" buang >> "$fixture/keylog"
for dir in "$v" "$w" "$ww"; do
    cmp "$bk" "$dir/Autoexecute/$buang_name"
    test "$before" = "$(stat -c %Y "$dir/Autoexecute/$buang_name")"
    test ! -e "$dir/Autoexecute/$nousigi_name"
    grep -Fxq personal "$dir/Autoexecute/personal.lua"
    grep -Fxq monitor "$dir/Autoexecute/relife_heartbeat.lua"
done
sync_clone "$one" "$bk,$nk,$buang,$nousigi" '' buang,nousigi,hinahub,bigfroot >> "$fixture/keylog"
for id in buang nousigi hinahub bigfroot; do test -s "$v/Autoexecute/relife_$id.lua"; done
# 00_ Priority Anti-Lag runs alongside other scripts without affecting personal scripts
al="$fixture/antilag-script"
sync_clone "$one" "$al,$bk" '' antilag,buang >> "$fixture/keylog"
cmp "$al" "$v/Autoexecute/00_relife_antilag.lua"
cmp "$bk" "$v/Autoexecute/$buang_name"
grep -Fxq personal "$v/Autoexecute/personal.lua"
grep -Fxq monitor "$v/Autoexecute/relife_heartbeat.lua"
sync_clone "$one" '' '' >> "$fixture/keylog"
test ! -e "$v/Autoexecute/00_relife_antilag.lua"
for id in buang nousigi hinahub bigfroot; do test ! -e "$v/Autoexecute/relife_$id.lua"; done
echo 'Multi-script selection, partial failure, targeted removal and clearing passed.'
if grep -Eq 'sample-buang|sample-nousigi|test-delta' "$fixture/keylog"; then exit 1; fi
echo 'Keyed AutoExecute checks passed in both per-clone layouts.'
# UGPhone shared Delta folder routing: syncs keyed scripts + anti-lag + license into /Delta
# without creating missing folders on SeaPhone/Redfinger/VSPhone.
ug_root="$fixture/ugphone"
mkdir -p "$ug_root/Delta/Autoexecute" "$ug_root/Delta/Internals/Cache"
echo keep-mine > "$ug_root/Delta/Autoexecute/mine.lua"
echo keep-hb > "$ug_root/Delta/Autoexecute/relife_heartbeat.lua"
replace_all=1
license_only=0
sync_shared_delta "$ug_root" "$al,$nk,$bk" "$key" antilag,nousigi,buang > "$fixture/uglog"
grep -Fx "delivered:shared_delta:Delta/Internals/Cache" "$fixture/uglog"
grep -Fx "licensed:shared_delta" "$fixture/uglog"
cmp "$al" "$ug_root/Delta/Autoexecute/00_relife_antilag.lua"
cmp "$nk" "$ug_root/Delta/Autoexecute/$nousigi_name"
cmp "$bk" "$ug_root/Delta/Autoexecute/$buang_name"
cmp "$key" "$ug_root/Delta/Internals/Cache/license"
grep -Fx keep-mine "$ug_root/Delta/Autoexecute/mine.lua"
grep -Fx keep-hb "$ug_root/Delta/Autoexecute/relife_heartbeat.lua"
# Device without a shared Delta folder (SeaPhone/Redfinger/VSPhone) is a clean no-op.
no_shared="$fixture/seaphone_no_shared"
mkdir -p "$no_shared"
test -z "$(sync_shared_delta "$no_shared" "$al,$nk" "$key" antilag,nousigi)"
test ! -e "$no_shared/Delta"
echo 'UGPhone shared-folder and Android/data routing checks passed.'
echo 'Clone storage checks passed.'
