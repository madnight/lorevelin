#!/usr/bin/env bash
# Runs only inside the disposable release emulator. Seed synthetic predecessor data,
# confirm the old app renders it, then replace the production APK without clearing data.
set -euo pipefail
previous="${1:?Previous signed APK required}"
candidate="${2:?Candidate signed APK required}"
package=org.beuke.localreader
activity="$package/$package.ReaderActivity"
id=bd9d0cfa-9d73-4e31-b110-d1267dbb86ad
title='Release upgrade checkpoint'
library="/data/user/0/$package/files/library-v2"
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT

wait_for_library() {
  local required_title="$1" required_progress="$2" deadline=$((SECONDS+60))
  while true; do
    adb shell uiautomator dump /sdcard/lorevelin-upgrade.xml >/dev/null 2>&1 || true
    adb shell cat /sdcard/lorevelin-upgrade.xml > "$fixture/ui.xml" || true
    if grep -Fq "$required_title" "$fixture/ui.xml" &&
       grep -Fq "$required_progress" "$fixture/ui.xml"; then
      return
    fi
    (( SECONDS < deadline )) || { cat "$fixture/ui.xml"; echo 'Upgrade fixture not visible'; return 1; }
    sleep 2
  done
}

adb install "$previous"
adb shell svc wifi disable
adb shell svc data disable
adb shell am start -W -n "$activity"
# The empty-state explanatory copy can change independently of the library state.
wait_for_library 'Your library' '0 articles'

# Google APIs CI images are userdebug. Use root only to insert a small fictional
# schema-2 fixture, not to change anything during the actual package replacement.
adb shell am force-stop "$package"
adb root
adb wait-for-device
[[ "$(adb shell id -u | tr -d '\r')" == 0 ]]
owner="$(adb shell stat -c '%u:%g' "$library" | tr -d '\r')"
[[ "$owner" =~ ^[0-9]+:[0-9]+$ ]]
printf '%s\n' 'A local reading checkpoint. This fictional article was saved before the software update. Its body and progress must survive installation.' > "$fixture/$id.txt"
cat > "$fixture/index.json" <<JSON
{"schema":2,"lastId":null,"articles":[{"id":"$id","title":"$title","lang":"en","url":null,"duration":13,"voice":"auto","progress":0.37,"complete":false}]}
JSON
for name in "$id.txt" index.json; do
  adb push "$fixture/$name" "/data/local/tmp/lorevelin-upgrade-$name"
  adb shell "cp /data/local/tmp/lorevelin-upgrade-$name $library/$name && chown $owner $library/$name && chmod 600 $library/$name && restorecon $library/$name && rm /data/local/tmp/lorevelin-upgrade-$name"
done
adb unroot
adb wait-for-device
adb shell am start -W -n "$activity"
wait_for_library "$title" '37%'
adb shell am force-stop "$package"
adb install -r "$candidate"
adb shell am start -W -n "$activity"
wait_for_library "$title" '37%'
adb root
adb wait-for-device
adb shell cat "$library/$id.txt" > "$fixture/restored.txt"
cmp "$fixture/$id.txt" "$fixture/restored.txt"
adb unroot
adb wait-for-device
echo "Verified $(basename "$previous") -> $(basename "$candidate"): stored article, body and 37% checkpoint survived."
