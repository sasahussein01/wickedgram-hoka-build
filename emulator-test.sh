#!/bin/bash
# Emulator evidence for Wickedgram Hoka: login page with Google button,
# Google account picker attempt, browser OAuth fallback, and logs proving
# no Telegram MTProto connection. Runs inside android-emulator-runner.
set -x
mkdir -p evidence
APK=$(find apks -name "*x86_64*.apk" | head -n 1)
echo "APK=$APK" | tee evidence/apk.txt
ls -la "$APK" | tee -a evidence/apk.txt
sha256sum "$APK" | tee -a evidence/apk.txt

adb wait-for-device
adb shell getprop ro.build.version.sdk | tee evidence/device.txt
adb shell getprop ro.product.model | tee -a evidence/device.txt

adb install -r "$APK" | tee evidence/install.txt
adb logcat -c
adb shell am start -n com.wickedgram.messenger/org.telegram.messenger.hoka.HokaLoginActivity
sleep 8
adb exec-out screencap -p > evidence/01-login-google-button.png
adb shell uiautomator dump /sdcard/ui-login.xml
adb pull /sdcard/ui-login.xml evidence/ui-login.xml

# Tap the native Google button (find its bounds from the UI dump)
python3 - <<'PY' > evidence/tap-google.txt
import re
xml = open('evidence/ui-login.xml', encoding='utf-8', errors='replace').read()
m = re.search(r'text="[^"]*تسجيل الدخول بحساب Google"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
if not m:
    m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*text="[^"]*Google', xml)
if m:
    x = (int(m.group(1)) + int(m.group(3))) // 2
    y = (int(m.group(2)) + int(m.group(4))) // 2
    print(x, y)
else:
    print('')
PY
read TAP_X TAP_Y < evidence/tap-google.txt
if [ -n "$TAP_X" ]; then
  adb shell input tap "$TAP_X" "$TAP_Y"
  sleep 6
  adb exec-out screencap -p > evidence/02-google-account-picker.png
  adb shell uiautomator dump /sdcard/ui-picker.xml || true
  adb pull /sdcard/ui-picker.xml evidence/ui-picker.xml || true
  adb shell input keyevent 4
  sleep 2
fi

# Back on login page: tap browser OAuth fallback
adb shell uiautomator dump /sdcard/ui-login2.xml
adb pull /sdcard/ui-login2.xml evidence/ui-login2.xml
python3 - <<'PY' > evidence/tap-browser.txt
import re
xml = open('evidence/ui-login2.xml', encoding='utf-8', errors='replace').read()
m = re.search(r'text="[^"]*المتصفح[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
if m:
    print((int(m.group(1))+int(m.group(3)))//2, (int(m.group(2))+int(m.group(4)))//2)
else:
    print('')
PY
read TAP_X TAP_Y < evidence/tap-browser.txt
if [ -n "$TAP_X" ]; then
  adb shell input tap "$TAP_X" "$TAP_Y"
  sleep 10
  adb exec-out screencap -p > evidence/03-google-browser-oauth.png
  adb shell dumpsys activity activities | grep -A2 -i "topResumedActivity\|mResumedActivity" | head -n 20 > evidence/browser-activity.txt || true
  adb shell input keyevent 4
  sleep 2
fi

# Email login with wrong credentials: proves the app reaches the real
# Supabase Auth server (error comes back from hoka-chat, not localhost).
adb shell am start -n com.wickedgram.messenger/org.telegram.messenger.hoka.HokaLoginActivity
sleep 3
adb shell uiautomator dump /sdcard/ui-email.xml
adb pull /sdcard/ui-email.xml evidence/ui-email.xml
python3 - <<'PYEOF' > evidence/tap-email.txt
import re
xml = open('evidence/ui-email.xml', encoding='utf-8', errors='replace').read()
for label in ['البريد الإلكتروني', 'كلمة المرور', 'تسجيل الدخول']:
    m = re.search(r'(?:text|hint)="' + label + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if not m:
        m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*(?:text|hint)="' + label + '"', xml)
    print((int(m.group(1))+int(m.group(3)))//2, (int(m.group(2))+int(m.group(4)))//2) if m else print('')
PYEOF
cat evidence/tap-email.txt
EMAIL_X=$(sed -n 1p evidence/tap-email.txt | cut -d' ' -f1); EMAIL_Y=$(sed -n 1p evidence/tap-email.txt | cut -d' ' -f2)
PASS_X=$(sed -n 2p evidence/tap-email.txt | cut -d' ' -f1); PASS_Y=$(sed -n 2p evidence/tap-email.txt | cut -d' ' -f2)
LOGIN_X=$(sed -n 3p evidence/tap-email.txt | cut -d' ' -f1); LOGIN_Y=$(sed -n 3p evidence/tap-email.txt | cut -d' ' -f2)
if [ -n "$EMAIL_X" ] && [ -n "$PASS_X" ] && [ -n "$LOGIN_X" ]; then
  adb shell input tap "$EMAIL_X" "$EMAIL_Y"; sleep 1
  adb shell input text "hoka-test@example.org"; sleep 1
  adb shell input tap "$PASS_X" "$PASS_Y"; sleep 1
  adb shell input text "wrong-password-123"; sleep 1
  adb shell input keyevent 111; sleep 1
  adb shell input tap "$LOGIN_X" "$LOGIN_Y"
  sleep 6
  adb exec-out screencap -p > evidence/05-email-login-server-response.png
fi

# Relaunch app and collect network/log evidence
adb shell am start -n com.wickedgram.messenger/org.telegram.messenger.hoka.HokaLoginActivity
sleep 4
adb exec-out screencap -p > evidence/04-login-again.png
adb shell pidof com.wickedgram.messenger > evidence/pid.txt || true
adb shell cat /proc/net/tcp > evidence/proc-net-tcp.txt || true
adb shell cat /proc/net/tcp6 > evidence/proc-net-tcp6.txt || true
adb logcat -d > evidence/logcat-full.txt
grep -i "HokaSupabase" evidence/logcat-full.txt > evidence/logcat-hoka.txt || true
grep -iE "connectionsmanager|tgnet|mtproto|telegram.*dc|dc[0-9]\." evidence/logcat-full.txt > evidence/logcat-telegram-grep.txt || true
echo "=== Hoka log lines ==="
cat evidence/logcat-hoka.txt
echo "=== Telegram/MTProto grep (should show no connection) ==="
cat evidence/logcat-telegram-grep.txt
ls -la evidence/
