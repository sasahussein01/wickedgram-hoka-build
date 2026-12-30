#!/bin/bash
# Emulator evidence for Wickedgram Hoka v4:
#  1. ORIGINAL Telegram phone-number page (LoginActivity.PhoneView) with the
#     Google button inside it - real screenshots + UI dump.
#  2. Tap Google (Credential Manager picker / no-account status).
#  3. Tap the blue next FAB: alert, no MTProto.
#  4. Forced update: temporarily publish a test manifest (hokaVersion +1,
#     x86_64 entry ONLY so arm64 phones are unaffected), relaunch and prove:
#     install-permission dialog FIRST -> system settings -> grant ->
#     forced dialog (back does not dismiss) -> tap تحديث -> in-app download
#     -> Android installer. Manifest is restored afterwards (trap).
#  5. Logs proving no Telegram MTProto connection.
set -x
mkdir -p evidence
PKG=com.wickedgram.messenger
REPO="${GITHUB_REPOSITORY:-sasahussein01/wickedgram-hoka-build}"
MANIFEST_URL="https://raw.githubusercontent.com/${REPO}/main/updates/latest.json"
APK=$(find apks -name "*x86_64*.apk" | head -n 1)
echo "APK=$APK" | tee evidence/apk.txt
ls -la "$APK" | tee -a evidence/apk.txt
sha256sum "$APK" | tee -a evidence/apk.txt

adb wait-for-device
adb shell getprop ro.build.version.sdk | tee evidence/device.txt
adb shell getprop ro.product.model | tee -a evidence/device.txt

# Arabic locale comes from emulator-options -prop in the workflow.
adb shell getprop persist.sys.locale | tee -a evidence/device.txt

adb install -r "$APK" | tee evidence/install.txt
adb shell dumpsys package "$PKG" | grep -E "versionCode|versionName" | head -4 | tee -a evidence/apk.txt
adb logcat -c

launch_app() {
  adb shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
    -n "$PKG/org.telegram.ui.LaunchActivity"
}
dump_ui() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "evidence/$1" >/dev/null 2>&1
}
tap_text() {
  # $1 = ui xml file, $2 = substring to find in text/content-desc
  python3 - "$1" "$2" <<'PY' > evidence/tap.txt
import re, sys
xml = open(sys.argv[1], encoding='utf-8', errors='replace').read()
needle = sys.argv[2]
nodes = list(re.finditer(r'(?:text|content-desc)="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml))
for m in nodes:
    if m.group(1) == needle:
        print((int(m.group(2))+int(m.group(4)))//2, (int(m.group(3))+int(m.group(5)))//2)
        sys.exit(0)
for m in re.finditer(r'(?:text|content-desc)="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    if needle in m.group(1):
        print((int(m.group(2))+int(m.group(4)))//2, (int(m.group(3))+int(m.group(5)))//2)
        break
else:
    for m in re.finditer(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*(?:text|content-desc)="([^"]*)"', xml):
        if needle in m.group(5):
            print((int(m.group(1))+int(m.group(3)))//2, (int(m.group(2))+int(m.group(4)))//2)
            break
PY
  read TAP_X TAP_Y < evidence/tap.txt
  echo "tap '$2' -> $TAP_X $TAP_Y"
  if [ -n "$TAP_X" ]; then adb shell input tap "$TAP_X" "$TAP_Y"; return 0; fi
  return 1
}

dismiss_anr() {
  for i in 1 2 3 4 5; do
    dump_ui ui-anr.xml
    if grep -q "isn't responding" evidence/ui-anr.xml; then
      tap_text evidence/ui-anr.xml "Close app" || tap_text evidence/ui-anr.xml "Wait" || true
      sleep 3
    else
      break
    fi
  done
}

# --- 1. Original phone-number page with Google button ---
adb shell am force-stop com.google.android.apps.nexuslauncher || true
adb shell cmd locale set-app-locales "$PKG" --locales ar-EG || true
adb shell settings put system system_locales ar-EG || true
launch_app
sleep 10
dismiss_anr
adb exec-out screencap -p > evidence/01-original-phone-page-google.png
dump_ui ui-01-phone-page.xml
grep -o 'text="[^"]*"' evidence/ui-01-phone-page.xml | sort -u | tee evidence/ui-01-texts.txt

# --- 2. Tap the Google button inside the original page ---
if tap_text evidence/ui-01-phone-page.xml "تسجيل الدخول بحساب Google"; then
  sleep 7
  adb exec-out screencap -p > evidence/02-google-picker.png
  dump_ui ui-02-google.xml
  grep -o 'text="[^"]*"' evidence/ui-02-google.xml | sort -u | tee evidence/ui-02-texts.txt
  adb shell input keyevent 4
  sleep 3
fi

# --- 3. Blue next FAB: must show alert, never MTProto ---
adb shell am force-stop "$PKG"
launch_app
sleep 8
dump_ui ui-03-before-next.xml
# FAB content-desc is R.string.Done (تم / Done); fallback: bottom-right area
SIZE=$(adb shell wm size | grep -oE "[0-9]+x[0-9]+" | tail -1)
W=${SIZE%x*}; H=${SIZE#*x}
echo "screen $W x $H, tapping blue next FAB"
adb shell input tap $((W*12/100)) $((H*68/100))
sleep 3
dismiss_anr
adb exec-out screencap -p > evidence/03-next-button-no-mtproto.png
dump_ui ui-03-next.xml
tap_text evidence/ui-03-next.xml "حسنًا" || adb shell input keyevent 4
sleep 2

# --- 4. Forced-update test with a temporary test manifest ---
restore_manifest() {
  if [ -f evidence/manifest-original.json ]; then
    echo "Restoring original update manifest"
    SHA=$(gh api "repos/${REPO}/contents/updates/latest.json" --jq .sha 2>/dev/null)
    CONTENT=$(base64 -w0 evidence/manifest-original.json)
    gh api -X PUT "repos/${REPO}/contents/updates/latest.json" \
      -f message="Restore update manifest after emulator forced-update test" \
      -f content="$CONTENT" -f sha="$SHA" >/dev/null 2>&1 || true
  fi
}
trap restore_manifest EXIT

gh api "repos/${REPO}/contents/updates/latest.json" --jq .content | base64 -d > evidence/manifest-original.json
cat evidence/manifest-original.json
ORIGINAL_VERSION=$(python3 -c "import json; print(json.load(open('evidence/manifest-original.json'))['hokaVersion'])")
TEST_VERSION=$((ORIGINAL_VERSION + 1))
echo "manifest original v$ORIGINAL_VERSION, test v$TEST_VERSION"
python3 -c "import json; m=json.load(open('evidence/manifest-original.json')); assert m['apks']['x86_64']['url']; print('original manifest OK v', m['hokaVersion'])"
python3 - <<'PY'
import json
m = json.load(open('evidence/manifest-original.json', encoding='utf-8'))
test = {
    "hokaVersion": m["hokaVersion"] + 1,
    "versionName": "test-forced-update",
    "notesAr": "اختبار التحديث الإجباري على المحاكي فقط (x86_64).",
    # x86_64 ONLY: John's arm64 phone must not see this test update.
    "apks": {"x86_64": m["apks"]["x86_64"]},
}
json.dump(test, open('evidence/manifest-test.json', 'w', encoding='utf-8'), ensure_ascii=False, indent=2)
print(json.dumps(test, ensure_ascii=False))
PY
SHA=$(gh api "repos/${REPO}/contents/updates/latest.json" --jq .sha)
CONTENT=$(base64 -w0 evidence/manifest-test.json)
gh api -X PUT "repos/${REPO}/contents/updates/latest.json" \
  -f message="Emulator forced-update test manifest (x86_64 only, temporary)" \
  -f content="$CONTENT" -f sha="$SHA" | head -c 300; echo

# Wait until the raw manifest serves the test version
for i in $(seq 1 36); do
  V=$(gh api "repos/${REPO}/contents/updates/latest.json" --jq .content | base64 -d | python3 -c "import sys,json; print(json.load(sys.stdin).get('hokaVersion',0))" 2>/dev/null)
  echo "manifest hokaVersion=$V"
  [ "$V" = "$TEST_VERSION" ] && break
  sleep 10
done

# Permission must be asked FIRST, before the update dialog/download
adb shell appops set "$PKG" REQUEST_INSTALL_PACKAGES deny || true
adb shell am force-stop "$PKG"
launch_app
sleep 10
dismiss_anr
adb exec-out screencap -p > evidence/04-update-permission-first.png
dump_ui ui-04-permission.xml
grep -o 'text="[^"]*"' evidence/ui-04-permission.xml | sort -u | tee evidence/ui-04-texts.txt

if tap_text evidence/ui-04-permission.xml "فتح الإعدادات"; then
  sleep 5
  adb exec-out screencap -p > evidence/05-install-permission-settings.png
  dump_ui ui-05-settings.xml
  adb shell input keyevent 4
  sleep 3
fi

# Grant the permission (as the user would in settings) and relaunch
adb shell appops set "$PKG" REQUEST_INSTALL_PACKAGES allow || true
adb shell am force-stop "$PKG"
launch_app
sleep 10
dismiss_anr
adb exec-out screencap -p > evidence/06-forced-update-dialog.png
dump_ui ui-06-forced.xml
grep -o 'text="[^"]*"' evidence/ui-06-forced.xml | sort -u | tee evidence/ui-06-texts.txt

# Back button must NOT dismiss the forced dialog
adb shell input keyevent 4
sleep 2
adb exec-out screencap -p > evidence/07-back-does-not-dismiss.png
dump_ui ui-07-back.xml

# Tap تحديث: in-app download with progress, then Android installer
if tap_text evidence/ui-07-back.xml "تحديث"; then
  sleep 5
  adb exec-out screencap -p > evidence/08-downloading-update.png
  for i in $(seq 1 60); do
    dump_ui ui-08-installer.xml
    if grep -qE 'text="(Install|تثبيت|Update|تحديث التطبيق)"' evidence/ui-08-installer.xml && \
       adb shell dumpsys activity activities | grep -qi "packageinstaller"; then
      break
    fi
    sleep 5
  done
  adb exec-out screencap -p > evidence/09-android-installer.png
  dump_ui ui-09-installer.xml
  grep -o 'text="[^"]*"' evidence/ui-09-installer.xml | sort -u | tee evidence/ui-09-texts.txt
  adb shell dumpsys activity activities | grep -iE "topResumedActivity|mResumedActivity" | head -5 \
    | tee evidence/installer-activity.txt
fi

# Restore manifest and prove the dialog is gone on the real manifest
restore_manifest
trap - EXIT
for i in $(seq 1 36); do
  V=$(gh api "repos/${REPO}/contents/updates/latest.json" --jq .content | base64 -d | python3 -c "import sys,json; print(json.load(sys.stdin).get('hokaVersion',0))" 2>/dev/null)
  echo "restored manifest hokaVersion=$V"
  [ "$V" = "$ORIGINAL_VERSION" ] && break
  sleep 10
done
adb shell am force-stop "$PKG"
launch_app
sleep 10
dismiss_anr
adb exec-out screencap -p > evidence/10-login-after-restore.png
dump_ui ui-10-restored.xml

# --- 5. Logs: Hoka lines + no Telegram connection ---
adb shell pidof "$PKG" > evidence/pid.txt || true
adb logcat -d > evidence/logcat-full.txt
grep -i "HokaSupabase" evidence/logcat-full.txt > evidence/logcat-hoka.txt || true
grep -iE "connectionsmanager|tgnet|mtproto|telegram.*dc|dc[0-9]\." evidence/logcat-full.txt \
  > evidence/logcat-telegram-grep.txt || true
echo "=== Hoka log lines ==="
cat evidence/logcat-hoka.txt
echo "=== Telegram/MTProto grep ==="
cat evidence/logcat-telegram-grep.txt
ls -la evidence/
