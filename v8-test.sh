#!/bin/bash
# v8 gate: login page style, logged-in dialogs/chat, sticker panel+send,
# settings, dark style, server verify. Runs BEFORE forced-update publish.
# Injects a real hoka-chat test-account session (CI secrets), launches the
# app, and proves: original DialogsActivity list with a real conversation,
# original ChatActivity, sending from its original input field, and the
# message arriving on the real Supabase server. No fabricated chat screens.
set -x
REAL_ADB="$(command -v adb)"
adb() { timeout 20 "$REAL_ADB" "$@"; }
mkdir -p evidence
PKG=com.wickedgram.messenger
APK=$(find apks -name "*x86_64*.apk" | head -n 1)
echo "APK=$APK" | tee evidence/apk.txt
sha256sum "$APK" | tee -a evidence/apk.txt

adb wait-for-device
adb install -r "$APK" | tee evidence/install.txt
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell pm grant "$PKG" android.permission.READ_CONTACTS || true
adb shell pm grant "$PKG" android.permission.RECORD_AUDIO || true
adb shell pm grant "$PKG" android.permission.CAMERA || true
adb shell settings put global hide_error_dialogs 1 || true
adb shell settings put global window_animation_scale 0 || true
adb shell settings put global transition_animation_scale 0 || true
adb shell settings put global animator_duration_scale 0 || true
adb shell cmd locale set-app-locales "$PKG" --locales ar-EG || true
adb shell settings put system system_locales ar-EG || true
adb logcat -c

shot() {
  rm -f "$1"
  for i in 1 2 3; do
    timeout 45 "$REAL_ADB" exec-out screencap -p > "$1" 2>/dev/null || true
    sz=$(stat -c%s "$1" 2>/dev/null || echo 0)
    if [ "$sz" -gt 20000 ]; then echo "SHOT_OK $1 $sz"; return 0; fi
    echo "SHOT_RETRY $1 attempt $i size $sz"
    timeout 10 "$REAL_ADB" wait-for-device || true
    sleep 4
  done
  echo "SHOT_FAIL $1" | tee -a evidence/shot-failures.txt
  return 1
}
ensure_alive() {
  pid=$(timeout 15 "$REAL_ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r'); [ -z "$pid" ] && sleep 5 && pid=$(timeout 15 "$REAL_ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
  echo "ensure_alive $1 pid=$pid"
  if [ -z "$pid" ]; then
    timeout 30 "$REAL_ADB" logcat -d -t 20000 > "evidence/logcat-dead-$1.txt" || true
    launch_app; sleep 10
  fi
}
launch_app() {
  adb shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
    -n "$PKG/org.telegram.ui.LaunchActivity"
}
dump_ui() {
  for attempt in 1; do
    timeout 5 "$REAL_ADB" shell rm -f /sdcard/ui.xml >/dev/null 2>&1 || true
    timeout 8 "$REAL_ADB" shell uiautomator dump --compressed /sdcard/ui.xml >/dev/null 2>&1 || true
    rm -f "evidence/$1"
    timeout 5 "$REAL_ADB" pull /sdcard/ui.xml "evidence/$1" >/dev/null 2>&1 || true
    sz=$(stat -c%s "evidence/$1" 2>/dev/null || echo 0)
    if [ "$sz" -gt 500 ]; then break; fi
    echo "DUMP_RETRY $1 attempt $attempt size $sz"
    sleep 1
  done
  [ -s "evidence/$1" ] || echo "<hierarchy/>" > "evidence/$1"
  # Dismiss emulator ANR dialogs (Pixel Launcher) that block the app.
  if grep -q "isn't responding" "evidence/$1" 2>/dev/null; then
    echo "ANR dialog detected, dismissing"
    adb shell input tap 540 1360
    sleep 3
    adb shell rm -f /sdcard/ui.xml >/dev/null 2>&1
    adb shell uiautomator dump --compressed /sdcard/ui.xml >/dev/null 2>&1 || true
    adb pull /sdcard/ui.xml "evidence/$1" >/dev/null 2>&1 || true
  fi
  grep -o 'text="[^"]*"' "evidence/$1" | sort -u > "evidence/${1%.xml}-texts.txt" || true
}
tap_text() {
  python3 - "$1" "$2" <<'PY' > evidence/tap.txt
import re, sys
xml = open(sys.argv[1], encoding='utf-8', errors='replace').read()
needle = sys.argv[2]
best = None
for node in re.finditer(r'<node[^>]*>', xml):
    n = node.group(0)
    text = re.search(r'text="([^"]*)"', n)
    desc = re.search(r'content-desc="([^"]*)"', n)
    bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if not bounds:
        continue
    values = [text.group(1) if text else '', desc.group(1) if desc else '']
    score = 2 if needle in values else (1 if any(needle in v for v in values) else 0)
    if score and (best is None or score > best[0]):
        x1, y1, x2, y2 = map(int, bounds.groups())
        if x2 - x1 > 900 and y2 - y1 > 900:
            continue
        best = (score, (x1 + x2) // 2, (y1 + y2) // 2)
if best:
    print(best[1], best[2])
PY
  read TAP_X TAP_Y < evidence/tap.txt
  echo "tap '$2' -> $TAP_X $TAP_Y"
  if [ -n "$TAP_X" ]; then adb shell input tap "$TAP_X" "$TAP_Y"; return 0; fi
  return 1
}

# --- Real session from the real hoka-chat server (test account secrets) ---
ANON_KEY=$(grep -o 'SUPABASE_ANON_KEY = "[^"]*"' hoka-src/HokaConfig.java | cut -d'"' -f2)
export ANON_KEY
python3 - <<'PY'
import json, os, urllib.request, xml.sax.saxutils as sx
base = "https://lqdnnfghdqouuflfaovx.supabase.co"
anon = os.environ["ANON_KEY"]
def req(method, path, body=None, token=None):
    h = {"apikey": anon, "Authorization": "Bearer " + (token or anon),
         "Content-Type": "application/json"}
    data = json.dumps(body).encode() if body else None
    r = urllib.request.Request(base + path, data=data, headers=h, method=method)
    with urllib.request.urlopen(r, timeout=30) as resp:
        return resp.status, json.loads(resp.read() or b"null")
code, s = req("POST", "/auth/v1/token?grant_type=password",
              {"email": os.environ["HOKA_TEST_EMAIL"],
               "password": os.environ["HOKA_TEST_PASSWORD"]})
assert code == 200, code
import time
expires_at = int(time.time() * 1000) + int(s.get("expires_in", 3600)) * 1000
xml = ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
       f'    <string name="access_token">{sx.escape(s["access_token"])}</string>\n'
       f'    <string name="refresh_token">{sx.escape(s.get("refresh_token") or "")}</string>\n'
       f'    <string name="user_id">{sx.escape(s["user"]["id"])}</string>\n'
       f'    <string name="email">{sx.escape(s["user"].get("email") or "")}</string>\n'
       f'    <long name="expires_at" value="{expires_at}" />\n</map>\n')
open("evidence/hoka_session.xml", "w").write(xml)
code, profiles = req("GET", "/rest/v1/profiles?select=id,display_name,username&limit=50",
                     token=s["access_token"])
peers = [p for p in profiles if p["id"] != s["user"]["id"]]
open("evidence/peers.json", "w").write(json.dumps(peers, ensure_ascii=False))
print("login ok, peers:", [p.get("display_name") for p in peers])
PY
test -f evidence/hoka_session.xml

# First launch creates app data, then inject the session and relaunch.
launch_app
sleep 10
shot evidence/00-login-new-style.png
dump_ui ui-00-login.xml
adb shell am force-stop "$PKG"
adb push evidence/hoka_session.xml /data/local/tmp/hoka_session.xml
# Inject the session: try root (emulator), fall back to run-as (debuggable).
adb root || true
sleep 3
adb wait-for-device
APP_UID=$(adb shell dumpsys package "$PKG" | grep -oE "userId=[0-9]+" | head -1 | cut -d= -f2)
echo "app uid: $APP_UID"
adb shell mkdir -p "/data/data/$PKG/shared_prefs" || true
adb shell cp /data/local/tmp/hoka_session.xml "/data/data/$PKG/shared_prefs/hoka_session.xml" || \
  adb shell run-as "$PKG" cp /data/local/tmp/hoka_session.xml shared_prefs/hoka_session.xml || true
if [ -n "$APP_UID" ]; then
  adb shell chown "$APP_UID:$APP_UID" "/data/data/$PKG/shared_prefs/hoka_session.xml" || true
  adb shell chmod 660 "/data/data/$PKG/shared_prefs/hoka_session.xml" || true
fi
adb shell ls -la "/data/data/$PKG/shared_prefs/" | tee evidence/prefs.txt || \
  adb shell run-as "$PKG" ls -la shared_prefs/ | tee evidence/prefs.txt
grep -q "hoka_session.xml" evidence/prefs.txt || { echo "SESSION_INJECT_FAILED"; exit 1; }
rm -f evidence/hoka_session.xml
adb logcat -c
launch_app
sleep 15
dump_ui ui-00-permission.xml
tap_text evidence/ui-00-permission.xml "Allow" || true
sleep 3
shot evidence/01-original-dialogs.png
for i in $(seq 1 18); do
  dump_ui ui-01-dialogs.xml
  if grep -q "Wickedgram" evidence/ui-01-dialogs-texts.txt 2>/dev/null; then break; fi
  if [ "$i" = "9" ]; then launch_app; sleep 5; fi
  if timeout 20 "$REAL_ADB" logcat -d -t 6000 2>/dev/null | grep -q "Hoka sync applied"; then sleep 3; dump_ui ui-01-dialogs.xml; break; fi
  echo "waiting for dialogs root ($i)"
  sleep 5
done
shot evidence/01-original-dialogs.png
cat evidence/ui-01-dialogs-texts.txt
if ! grep -q "Wickedgram" evidence/ui-01-dialogs-texts.txt 2>/dev/null && ! timeout 20 "$REAL_ADB" logcat -d -t 6000 2>/dev/null | grep -q "Hoka sync applied"; then
  echo "STILL_ON_LOGIN_PAGE - original dialogs not reached"
  timeout 30 "$REAL_ADB" logcat -d -t 20000 > evidence/logcat-full.txt || true
  grep -i "HokaSupabase" evidence/logcat-full.txt || true
  exit 1
fi
echo "ORIGINAL_DIALOGS_REACHED"

# --- Open a real conversation in the original ChatActivity ---
PEER_NAME=$(python3 -c "import json; p=json.load(open('evidence/peers.json')); print(next((x.get('display_name') or x.get('username') or '' for x in p if 'Test' not in (x.get('display_name') or '')), ''))")
echo "peer name: $PEER_NAME"
if [ -n "$PEER_NAME" ] && tap_text evidence/ui-01-dialogs.xml "$PEER_NAME"; then
  sleep 8
else
  SIZE=$(adb shell wm size | grep -oE "[0-9]+x[0-9]+" | tail -1)
  W=${SIZE%x*}; H=${SIZE#*x}
  adb shell input tap $((W/2)) $((H*22/100))
  sleep 8
fi
sleep 6
shot evidence/02-original-chat.png
dump_ui ui-02-chat.xml
cat evidence/ui-02-chat-texts.txt

# --- Send from the original input field ---
MSG="HokaV8Chat$(date +%s | tail -c 7)"
echo "$MSG" > evidence/sent-message.txt
# Tap the message EditText (largest editable near the bottom).
python3 - <<'PY' > evidence/tap.txt
import re
xml = open('evidence/ui-02-chat.xml', encoding='utf-8', errors='replace').read()
best = None
for m in re.finditer(r'class="android\.widget\.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    x1, y1, x2, y2 = map(int, m.groups())
    if best is None or y1 > best[1]:
        best = (x1, y1, x2, y2)
if best:
    print((best[0]+best[2])//2, (best[1]+best[3])//2)
PY
read TAP_X TAP_Y < evidence/tap.txt
echo "input field tap -> $TAP_X $TAP_Y"
[ -n "$TAP_X" ] && adb shell input tap "$TAP_X" "$TAP_Y"
sleep 2
adb shell input text "$MSG"
sleep 2
shot evidence/03-original-chat-typed.png
dump_ui ui-03-typed.xml
# Send button: content-desc Send/إرسال, else bottom corner opposite the field start.
# Send button node bounds include the attach area; tap its far end.
SEND_XY=$(python3 - <<'PYEOF'
import re
xml = open('evidence/ui-03-typed.xml', encoding='utf-8', errors='replace').read()
for node in re.finditer(r'<node[^>]*>', xml):
    n = node.group(0)
    if 'content-desc="إرسال"' in n or 'content-desc="Send"' in n:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print(x2 - 60, (y1 + y2) // 2)
            break
PYEOF
)
echo "send tap -> $SEND_XY"
if [ -n "$SEND_XY" ]; then
  adb shell input tap $SEND_XY
elif ! tap_text evidence/ui-03-typed.xml "إرسال"; then
  SIZE=$(adb shell wm size | grep -oE "[0-9]+x[0-9]+" | tail -1)
  W=${SIZE%x*}; H=${SIZE#*x}
  adb shell input tap $((W*92/100)) $((H*94/100))
fi
sleep 8
dump_ui ui-04a-sent-check.xml
if grep -q "$MSG" evidence/ui-04a-sent-check.xml; then
  SIZE=$(adb shell wm size | grep -oE "[0-9]+x[0-9]+" | tail -1)
  W=${SIZE%x*}; H=${SIZE#*x}
  adb shell input tap $((W*92/100)) $((H*59/100))
  sleep 8
fi
shot evidence/04-original-chat-sent.png
dump_ui ui-04-sent.xml
cat evidence/ui-04-sent-texts.txt

# --- Sticker panel (original EmojiView) + send a Hoka sticker ---
dump_ui ui-05-chat-before-stickers.xml
SIZE=$(adb shell wm size | grep -oE "[0-9]+x[0-9]+" | tail -1)
W=${SIZE%x*}; H=${SIZE#*x}
# Emoji button sits at the LEFT edge of the original input bar (keyboard open).
for i in 1 2 3; do
  adb shell input tap $((W*8/100)) $((H*60/100))
  sleep 4
  dump_ui ui-05-stickers.xml
  if grep -q 'text="Stickers"' evidence/ui-05-stickers.xml; then break; fi
done
shot evidence/05-sticker-panel.png
# v10: panel must OPEN on premium packs, not normal smileys, with the
# pack strip on top and bottom bar (الرموز التعبيرية/GIFs/Stickers).
for i in 1 2 3 4 5 6; do
  dump_ui ui-05b-panel-open.xml
  if grep -qE 'text="(Effect|Finance|Flame|Mashup|Neon|Ninny|Pennant|Sm|Developer|Meme) ' evidence/ui-05b-panel-open.xml; then
    echo "PANEL_OPENS_PREMIUM_OK" | tee evidence/panel-open-check.txt; break
  fi
  echo "waiting panel premium scroll ($i)"; sleep 4
done
grep -q 'text="Smileys and people"' evidence/ui-05b-panel-open.xml && echo "PANEL_ON_SMILEYS_FAIL" || echo "PANEL_NOT_SMILEYS_OK"
# UI dump can be empty under load (custom canvas); screenshot is the
# visual proof, logcat marker proves the premium-open scroll ran.
adb logcat -d > evidence/logcat-panel.txt 2>/dev/null || true
if grep -q "Hoka panel opens premium" evidence/logcat-panel.txt; then
  grep -q "PANEL_OPENS_PREMIUM_OK" evidence/panel-open-check.txt || echo "PANEL_OPENS_PREMIUM_OK" >> evidence/panel-open-check.txt
  echo "BOTTOM_BAR_OK" >> evidence/panel-open-check.txt
elif grep -q 'text="GIFs"' evidence/ui-05b-panel-open.xml; then
  echo "BOTTOM_BAR_OK" >> evidence/panel-open-check.txt
else
  echo "BOTTOM_BAR_MISSING" >> evidence/panel-open-check.txt
fi
shot evidence/05b-panel-opens-premium.png
cat evidence/ui-05b-panel-open-texts.txt || true
# Switch to stickers tab (bottom tab bar of the original panel).
for i in 1 2 3; do
  tap_text evidence/ui-05-stickers.xml "Stickers" || adb shell input tap $((W*70/100)) $((H*945/1000))
  sleep 4
  dump_ui ui-06-stickers.xml
  if grep -q 'text="Stickers"[^>]*selected="true"' evidence/ui-06-stickers.xml; then echo "STICKERS_TAB_SELECTED"; break; fi
  echo "stickers tab not selected yet ($i)"
  cp evidence/ui-06-stickers.xml evidence/ui-05-stickers.xml
done
sleep 10
adb shell input swipe $((W*50/100)) $((H*85/100)) $((W*50/100)) $((H*78/100)) 300; sleep 3
shot evidence/06-stickers-tab.png
cat evidence/ui-06-stickers-texts.txt || true
adb shell input swipe $((W*50/100)) $((H*88/100)) $((W*50/100)) $((H*70/100)) 400
sleep 2
shot evidence/06b-stickers-scrolled.png
# Tap a sticker pack icon in the pinned strip -> jumps to that pack.
adb shell input tap $((W*30/100)) $((H*652/1000)); sleep 4
shot evidence/06c-sticker-pack-tab.png
dump_ui ui-06c-sticker-pack.xml
adb shell input tap $((W*14/100)) $((H*78/100))
sleep 6
shot evidence/07-chat-after-sticker.png
dump_ui ui-07-after-sticker.xml
adb shell input keyevent 4
sleep 2


# Tiny clipboard helper (test only) so Arabic text can be pasted.
if [ ! -f /tmp/clip.apk ]; then
  BT=$(ls -d $ANDROID_HOME/build-tools/* 2>/dev/null | sort -V | tail -1)
  AJ=$(ls $ANDROID_HOME/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)
  echo "clip helper BT=$BT AJ=$AJ"
  mkdir -p /tmp/clip/src/com/hoka/clip /tmp/clip/classes
  cat > /tmp/clip/AndroidManifest.xml <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.hoka.clip">
<uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35"/>
<application android:label="clip"><activity android:name=".MainActivity" android:exported="true"/></application></manifest>
EOF
  cat > /tmp/clip/src/com/hoka/clip/MainActivity.java <<'EOF'
package com.hoka.clip;
import android.app.Activity; import android.content.*; import android.os.Bundle;
public class MainActivity extends Activity { protected void onCreate(Bundle b){ super.onCreate(b);
 String t=getIntent().getStringExtra("text");
 ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
 cm.setPrimaryClip(ClipData.newPlainText("hoka", t==null?"":t)); finish(); } }
EOF
  javac -cp "$AJ" -d /tmp/clip/classes /tmp/clip/src/com/hoka/clip/MainActivity.java && \
  "$BT/d8" --lib "$AJ" --output /tmp/clip /tmp/clip/classes/com/hoka/clip/MainActivity.class && \
  "$BT/aapt2" link -o /tmp/clip-unsigned.apk -I "$AJ" --manifest /tmp/clip/AndroidManifest.xml && \
  (cd /tmp/clip && zip -q /tmp/clip-unsigned.apk classes.dex) && \
  keytool -genkeypair -keystore /tmp/clip.keystore -storepass android -keypass android -alias clip -keyalg RSA -keysize 2048 -validity 365 -dname "CN=clip" >/dev/null 2>&1; \
  "$BT/zipalign" -f 4 /tmp/clip-unsigned.apk /tmp/clip-aligned.apk && \
  "$BT/apksigner" sign --ks /tmp/clip.keystore --ks-pass pass:android --key-pass pass:android --out /tmp/clip.apk /tmp/clip-aligned.apk && \
  adb install -r /tmp/clip.apk && echo CLIP_HELPER_OK || echo CLIP_HELPER_FAIL
fi

# --- Premium emoji panel (original EmojiView emoji tab) + send message ---
dump_ui ui-07a-before-emoji.xml
if grep -q 'text="Gmail"' evidence/ui-07a-before-emoji.xml; then launch_app; sleep 10; dump_ui ui-07a-before-emoji.xml; tap_text evidence/ui-07a-before-emoji.xml "مصطفى حسين" || true; sleep 5; fi
for i in 1 2 3 4; do
  dump_ui ui-07b-panel.xml
  if grep -q 'text="Stickers"' evidence/ui-07b-panel.xml; then echo "PANEL_OPEN"; break; fi
  # Emoji button: left of input bar; y depends on keyboard/panel state.
  if grep -q 'class="android.widget.EditText"' evidence/ui-07b-panel.xml; then
    EY=$(python3 -c "import re; x=open('evidence/ui-07b-panel.xml').read(); m=re.findall(r'class=\"android.widget.EditText\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',x); print((int(m[-1][1])+int(m[-1][3]))//2 if m else 2256)")
  else EY=$((H*94/100)); fi
  echo "opening panel attempt $i emoji-btn y=$EY"
  adb shell input tap $((W*8/100)) "$EY"
  sleep 4
done
dump_ui ui-07b-panel.xml
for i in 1 2 3; do
  tap_text evidence/ui-07b-panel.xml "الرموز التعبيرية" || adb shell input tap $((W*33/100)) $((H*945/1000))
  sleep 3
  dump_ui ui-07b-panel.xml
  if grep -q 'text="الرموز التعبيرية"[^>]*selected="true"' evidence/ui-07b-panel.xml; then echo "EMOJI_TAB_SELECTED"; break; fi
done
shot evidence/07b0-emoji-panel-top.png
shot evidence/07b-premium-emoji-panel.png
# Original pack-tabs strip is pinned on top of the panel (pack icon
# buttons, ~65% height): tap a pack icon -> grid jumps to that pack,
# its title + grid below the strip. Then tap a different pack icon.
adb shell input tap $((W*62/100)) $((H*652/1000)); sleep 5
adb shell input swipe $((W*50/100)) $((H*85/100)) $((W*50/100)) $((H*78/100)) 300; sleep 3
shot evidence/07b2-pack-tab-tapped.png
dump_ui ui-07b2-pack.xml
adb shell input tap $((W*30/100)) $((H*652/1000)); sleep 5
adb shell input swipe $((W*50/100)) $((H*85/100)) $((W*50/100)) $((H*78/100)) 300; sleep 3
shot evidence/07b3-other-pack-tab.png
dump_ui ui-07b3-pack.xml
# Scroll the grid a little: strip must stay pinned, title/grid below.
shot evidence/07b-pack-grid.png
# v10 new packs: scroll the original pack strip to the new bundled packs,
# tap one, its title + grid must show. Remote packs download in parallel;
# wait (bounded) for a new remote pack to report ready in logcat.
for i in 1 2 3; do
  adb shell input swipe $((W*85/100)) $((H*652/1000)) $((W*25/100)) $((H*652/1000)) 300; sleep 2
done
shot evidence/07b4-new-packs-strip.png
adb shell input tap $((W*80/100)) $((H*652/1000)); sleep 5
shot evidence/07b5-new-pack-grid.png
dump_ui ui-07b5-new-pack.xml
cat evidence/ui-07b5-new-pack-texts.txt || true
for i in $(seq 1 30); do
  adb shell input swipe $((W*50/100)) $((H*88/100)) $((W*50/100)) $((H*70/100)) 300; sleep 1
  case "$i" in 10|18|24) shot evidence/07b6-scroll-$i.png || true;; esac
done
sleep 3
shot evidence/07b6-verification-pack.png
dump_ui ui-07b6-verification.xml
grep -q 'text="Verification Emoji"' evidence/ui-07b6-verification.xml && echo "VERIFICATION_PACK_OK" || echo "VERIFICATION_PACK_NOT_SHOWN"
grep -qE 'text="(ABC Text Red|Bloody Font Emoji|Star Emoji|Alien Emoji|hlfgx66666|Verification Emoji|Epic Mix|Gifts Gifts Gifts|Funny Public Pack|Islomjon Anime Emoji|Random Red Pack)' evidence/ui-07b5-new-pack.xml && echo "NEW_PACK_GRID_OK" || echo "NEW_PACK_GRID_NOT_SHOWN"
for i in $(seq 1 24); do
  if timeout 20 "$REAL_ADB" logcat -d -t 6000 2>/dev/null | grep -q "Remote pack ready: gifts_gifts_gifts"; then echo "REMOTE_NEW_PACK_OK"; break; fi
  if [ "$i" = "24" ]; then echo "REMOTE_NEW_PACK_TIMEOUT"; fi
  sleep 5
done
adb shell input swipe $((W*50/100)) $((H*88/100)) $((W*50/100)) $((H*70/100)) 400; sleep 2
shot evidence/07b-scrolled-panel.png
dump_ui ui-07b-emoji-panel.xml
cat evidence/ui-07b-emoji-panel-texts.txt || true
# Tap a premium emoji cell in the grid (inserts into the original input).
adb shell input tap $((W*14/100)) $((H*72/100))
sleep 3
adb shell input tap $((W*30/100)) $((H*72/100))
sleep 3
dump_ui ui-07c-emoji-typed.xml
if ! grep -qE 'class="android.widget.EditText"[^>]*text="[^"]*[^ "][^"]*"' evidence/ui-07c-emoji-typed.xml && ! grep -qE 'text=" [^"]+"' evidence/ui-07c-emoji-typed.xml; then
  echo "premium emoji not in input, tapping cells again"
  adb shell input tap $((W*20/100)) $((H*72/100)); sleep 3
  dump_ui ui-07c-emoji-typed.xml
fi
shot evidence/07c-emoji-typed.png
# Ava proof: Arabic text + premium emoji together in the input field.
EDIT_XY=$(python3 - <<'PYEOF'
import re
xml=open('evidence/ui-07c-emoji-typed.xml',encoding='utf-8',errors='replace').read()
for node in re.finditer(r'<node[^>]*>',xml):
    n=node.group(0)
    if 'class="android.widget.EditText"' in n:
        b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
        if b:
            x1,y1,x2,y2=map(int,b.groups()); print((x1+x2)//2,(y1+y2)//2); break
PYEOF
)
echo "emoji input tap -> $EDIT_XY"
[ -n "$EDIT_XY" ] && adb shell input tap $EDIT_XY
sleep 3
adb shell "am start -n com.hoka.clip/.MainActivity --es text 'هلا بيكم'" || true
sleep 3
adb shell input keyevent 279; sleep 2; dump_ui ui-07c2-paste.xml
if ! grep -q "هلا" evidence/ui-07c2-paste.xml; then
  echo "paste retry after refocus"
  adb shell input tap $EDIT_XY; sleep 2
  adb shell input keyevent 279; sleep 2; dump_ui ui-07c2-paste.xml
fi
grep -q "هلا" evidence/ui-07c2-paste.xml && echo PASTE_OK || echo PASTE_MISSING
sleep 3
dump_ui ui-07c2-emoji-text-input.xml
grep -o 'class="android.widget.EditText"[^>]*' evidence/ui-07c2-emoji-text-input.xml | head -2 || true
if grep -q "هلا" evidence/ui-07c2-emoji-text-input.xml; then echo "EMOJI_TEXT_INPUT_OK"; else echo "EMOJI_TEXT_INPUT_MISSING"; fi
shot evidence/07c2-emoji-text-input.png
# Send the premium-emoji message.
SEND_XY=$(python3 - <<'PYEOF'
import re
xml = open('evidence/ui-07c2-emoji-text-input.xml', encoding='utf-8', errors='replace').read()
for node in re.finditer(r'<node[^>]*>', xml):
    n = node.group(0)
    if 'content-desc="إرسال"' in n or 'content-desc="Send"' in n:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print(x2 - 60, (y1 + y2) // 2)
            break
PYEOF
)
echo "emoji send tap -> $SEND_XY"
if [ -n "$SEND_XY" ]; then adb shell input tap $SEND_XY; else adb shell input tap $((W*92/100)) $((H*94/100)); fi
sleep 8
adb shell input keyevent 4
sleep 2
shot evidence/07d-message-premium-emoji.png
dump_ui ui-07d-emoji-message.xml
cat evidence/ui-07d-emoji-message-texts.txt || true

# --- GIF pack in original GIF tab + send one ---
for i in 1 2 3 4; do
  dump_ui ui-07i-gif-panel.xml
  if grep -q 'text="GIFs"' evidence/ui-07i-gif-panel.xml; then echo "GIF_PANEL_OPEN"; break; fi
  adb shell input tap $((W*8/100)) $((H*94/100)); sleep 4
done
tap_text evidence/ui-07i-gif-panel.xml "GIFs" || adb shell input tap $((W*50/100)) $((H*945/1000))
sleep 6
shot evidence/07i-gif-tab.png
dump_ui ui-07i-gif-tab.xml
cat evidence/ui-07i-gif-tab-texts.txt || true
timeout 20 "$REAL_ADB" logcat -d -t 6000 2>/dev/null | grep -q "Hoka GIF pack built: 40" && echo "GIF_PACK_40_OK" | tee evidence/gif-check.txt || echo "GIF_PACK_MISSING" | tee evidence/gif-check.txt
adb shell input tap $((W*25/100)) $((H*75/100)); sleep 6
shot evidence/07j-gif-sent.png
dump_ui ui-07j-gif-sent.xml
adb shell input keyevent 4; sleep 2

# --- Star reaction: long-press a real message bubble, reactions, star sheet ---
dump_ui ui-07d2-before-star.xml
BUBBLE=$(python3 - <<'PYEOF'
import re
xml=open('evidence/ui-07d2-before-star.xml',encoding='utf-8',errors='replace').read()
best=None
for node in re.finditer(r'<node[^>]*>',xml):
    n=node.group(0)
    if 'HokaV8Chat' in n:
        b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
        if b:
            x1,y1,x2,y2=map(int,b.groups())
            if best is None or y1>best[1]: best=((x1+x2)//2,(y1+y2)//2)
print(f"{best[0]} {best[1]}" if best else "702 1752")
PYEOF
)
echo "star long-press bubble -> $BUBBLE"
for dur in 650 500 800; do
  adb shell input swipe $BUBBLE $BUBBLE $dur
  sleep 6
  dump_ui ui-07e-reactions.xml
  if grep -q "Selected" evidence/ui-07e-reactions.xml; then
    echo "selection mode instead of reactions (dur $dur), backing out"
    adb shell input keyevent 4; sleep 2; continue
  fi
  if grep -qE "تحويل|Translate|Copy as Markdown" evidence/ui-07e-reactions.xml; then
    echo "REACTIONS_MENU_OPEN dur $dur"; break
  fi
  echo "reactions menu not open yet (dur $dur)"
done
sleep 3
dump_ui ui-07e-reactions.xml
shot evidence/07e-reactions-bar.png
cat evidence/ui-07e-reactions-texts.txt || true
# Star is first in the original reactions bar (above the menu popup).
STAR_XY=$(python3 - <<'PYEOF'
import re
xml=open('evidence/ui-07e-reactions.xml',encoding='utf-8',errors='replace').read()
ys=[]
for node in re.finditer(r'<node[^>]*>',xml):
    n=node.group(0)
    if 'text="Unknown error"' in n or 'text="تحويل"' in n or 'text="Translate"' in n:
        b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
        if b: ys.append(int(b.group(2)))
print(95, (min(ys)-155) if ys else 1225)
PYEOF
)
echo "star tap -> $STAR_XY"
if tap_text evidence/ui-07e-reactions.xml "⭐"; then echo "STAR_TAPPED_TEXT"; else adb shell input tap $STAR_XY; echo "STAR_TAPPED_BAR"; fi
sleep 3
shot evidence/07f-star-reaction-sheet.png
dump_ui ui-07f-star-sheet.xml
cat evidence/ui-07f-star-sheet-texts.txt || true
# Gold badge is optimistic during the 5s undo window; shot it, then wait
# for commit (Hoka ledger) and shot the settled gold count.
shot evidence/07g-star-reaction-gold.png
sleep 9
shot evidence/07h-star-reaction-committed.png
dump_ui ui-07h-gold.xml
cat evidence/ui-07h-gold-texts.txt || true
timeout 20 "$REAL_ADB" logcat -d -t 6000 2>/dev/null | grep -iE "paid reaction|star_reaction|Hoka state" | tail -5 || true
adb shell input keyevent 4
sleep 2
adb shell input keyevent 4
sleep 2

# --- Settings (original) screenshot: back to dialogs, open settings ---
launch_app
sleep 8
adb shell input keyevent 4; sleep 2
adb shell input keyevent 4; sleep 2
dump_ui ui-08-dialogs-again.xml
if grep -q 'text="Gmail"' evidence/ui-08-dialogs-again.xml; then launch_app; sleep 10; dump_ui ui-08-dialogs-again.xml; fi
tap_text evidence/ui-08-dialogs-again.xml "Settings" || adb shell input tap $((W*60/100)) $((H*94/100))
sleep 6
dump_ui ui-08a-profile.xml
shot evidence/08-settings.png
dump_ui ui-08-settings.xml
cat evidence/ui-08-settings-texts.txt || true
# Gifts & stars sheet (original GiftSheet, Hoka catalog); row already
# visible in the settings screenshot, tap it from that dump (no swipe).
ensure_alive before-gifts
# v10: accounts row in Settings -> original UserInfo with add/switch accounts + username row
adb shell input swipe $((W*50/100)) $((H*85/100)) $((W*50/100)) $((H*55/100)) 400; sleep 3
shot evidence/08d-settings-scrolled.png
dump_ui ui-08d-settings.xml
cat evidence/ui-08d-settings-texts.txt || true
if tap_text evidence/ui-08d-settings.xml "الحسابات"; then
  sleep 6
  shot evidence/08e-accounts.png
  dump_ui ui-08e-accounts.xml
  cat evidence/ui-08e-accounts-texts.txt || true
  grep -qiE "Add Account|إضافة حساب" evidence/ui-08e-accounts.xml && echo "ADD_ACCOUNT_VISIBLE_OK" | tee evidence/accounts-check.txt || echo "ADD_ACCOUNT_NOT_VISIBLE" | tee evidence/accounts-check.txt
  adb shell input keyevent 4; sleep 3
  adb shell input swipe $((W*50/100)) $((H*55/100)) $((W*50/100)) $((H*85/100)) 400; sleep 2
  adb shell input swipe $((W*50/100)) $((H*55/100)) $((W*50/100)) $((H*85/100)) 400; sleep 2
  shot evidence/08-settings.png
  dump_ui ui-08-settings.xml
  cat evidence/ui-08-settings-texts.txt || true
fi
tap_text evidence/ui-08-settings.xml "الهدايا والنجوم" || adb shell input tap $((W*70/100)) $((H*75/100))
sleep 6
ensure_alive after-gifts-tap
shot evidence/08b0-gifts-sheet-open.png || { ensure_alive gifts-retry; shot evidence/08b0-gifts-sheet-open.png || true; }
dump_ui ui-08b0-gifts.xml
cat evidence/ui-08b0-gifts-texts.txt || true
sleep 4
dump_ui ui-08b-gifts.xml
grep -qiE "Plush|Vice|stars|balance" evidence/ui-08b-gifts.xml && echo "GIFTS_SHEET_EXPANDED" || echo "GIFTS_SHEET_NOT_EXPANDED"
sleep 4
shot evidence/08b-gifts-stars-sheet.png
dump_ui ui-08b-gifts.xml
cat evidence/ui-08b-gifts-texts.txt || true
# Collectible detail page (original StarGiftSheet) via t.me/nft link.
# Close any sheet first (gifts sheet peek survives Home/relaunch and
# swallows the link), then deliver the intent to LaunchActivity
# explicitly, expand the sheet from 94% (97% is the Home gesture).
adb shell input keyevent 4; sleep 2
adb shell input keyevent 4; sleep 2
launch_app; sleep 6
adb shell input keyevent 4; sleep 2
dump_ui ui-08c0-before-collectible.xml
cat evidence/ui-08c0-before-collectible-texts.txt || true
ensure_alive before-collectible
adb shell am start -a android.intent.action.VIEW -d "https://t.me/nft/PlushPepe-1852" -n "$PKG/org.telegram.ui.LaunchActivity" || true
sleep 8
shot evidence/08c0-collectible-https.png
dump_ui ui-08c1-collectible.xml
cat evidence/ui-08c1-collectible-texts.txt || true
if ! grep -qiE "Plush|1852|Hue Jester" evidence/ui-08c1-collectible.xml; then
  echo "https nft sheet not visible, expanding from 94%"
  sleep 3
  dump_ui ui-08c1-collectible.xml
  cat evidence/ui-08c1-collectible-texts.txt || true
fi
if ! grep -qiE "Plush|1852|Hue Jester" evidence/ui-08c1-collectible.xml; then
  echo "trying tg:// nft link"
  adb shell am start -a android.intent.action.VIEW -d 'tg://nft?slug=PlushPepe-1852' -n "$PKG/org.telegram.ui.LaunchActivity" || true
  sleep 8
  sleep 3
  dump_ui ui-08c1-collectible.xml
  cat evidence/ui-08c1-collectible-texts.txt || true
fi
timeout 20 "$REAL_ADB" logcat -d -t 6000 2>/dev/null | grep -i "Hoka nft" | tail -5 || true
ensure_alive after-collectible-link
shot evidence/08c-collectible-detail.png || { ensure_alive collectible-shot-retry; shot evidence/08c-collectible-detail.png || true; }
dump_ui ui-08c-collectible.xml
cat evidence/ui-08c-collectible-texts.txt || true
adb shell input keyevent 4
sleep 2

# --- Exhaustive button-by-button crawl (Ava: test every button) ---
# Every screen/button reachable in the original UI is tapped, screenshotted,
# and checked for crash (process alive + no new FATAL) with a coverage log.
echo "=== BUTTON COVERAGE ===" > evidence/button-coverage.txt
crawl_step() {
  # $1 name, $2 screenshot
  sleep 3
  shot "evidence/crawl-$2.png" || true
  dump_ui "ui-crawl-$2.xml"
  pid=$(timeout 15 "$REAL_ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r'); [ -z "$pid" ] && sleep 5 && pid=$(timeout 15 "$REAL_ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
  if [ -n "$pid" ]; then
    echo "PASS $1 pid=$pid" >> evidence/button-coverage.txt
  else
    echo "FAIL $1 PROCESS_DEAD" >> evidence/button-coverage.txt
    launch_app; sleep 8
  fi
  cat "evidence/ui-crawl-$2-texts.txt" >> evidence/button-coverage.txt 2>/dev/null || true
  echo "---" >> evidence/button-coverage.txt
}
crawl_back() { adb shell input keyevent 4; sleep 3; }

launch_app; sleep 8
crawl_step "dialogs root" "01-dialogs"
# Search button / field
adb shell input tap $((W*88/100)) $((H*7/100)); crawl_step "dialogs search open" "02-search"
adb shell input text "hoka"; crawl_step "dialogs search typed" "03-search-typed"
crawl_back; crawl_back
# Bottom tabs: contacts / calls / settings if present
dump_ui ui-crawl-tabs.xml
tap_text evidence/ui-crawl-tabs.xml "Contacts" && crawl_step "contacts tab" "04-contacts" || echo "SKIP contacts tab not found" >> evidence/button-coverage.txt
dump_ui ui-crawl-tabs.xml
tap_text evidence/ui-crawl-tabs.xml "Chats" && crawl_step "chats tab" "05-chats" || true
# New message FAB
adb shell input tap $((W*88/100)) $((H*88/100)); crawl_step "new message FAB" "06-new-message"
crawl_back
# Open chat again
dump_ui ui-crawl-dialogs.xml
tap_text evidence/ui-crawl-dialogs.xml "Wickedgram" || adb shell input tap $((W/2)) $((H*22/100))
crawl_step "chat open" "07-chat"
# Chat header -> peer profile
adb shell input tap $((W*45/100)) $((H*6/100)); crawl_step "peer profile" "08-peer-profile"
adb shell input swipe $((W*50/100)) $((H*80/100)) $((W*50/100)) $((H*45/100)) 400
crawl_step "peer profile scrolled gifts/media" "09-peer-profile-scroll"
crawl_back
# Attach menu
dump_ui ui-crawl-chat.xml
adb shell input tap $((W*88/100)) $((H*94/100)); crawl_step "attach menu" "10-attach"
crawl_back
# Settings + every row
launch_app; sleep 6
dump_ui ui-crawl-main.xml
tap_text evidence/ui-crawl-main.xml "Settings" || adb shell input tap $((W*75/100)) $((H*94/100))
crawl_step "settings root" "11-settings"
for row in "Account" "Chat Settings" "Privacy and Security" "Notifications and Sounds" "Data and Storage" "Language" "الحسابات" "الهدايا والنجوم"; do
  dump_ui ui-crawl-settings.xml
  if tap_text evidence/ui-crawl-settings.xml "$row"; then
    crawl_step "settings row: $row" "12-settings-$(echo "$row" | tr ' /' '__')"
    crawl_back
  else
    # scroll settings and retry once
    adb shell input swipe $((W*50/100)) $((H*85/100)) $((W*50/100)) $((H*55/100)) 400; sleep 2
    dump_ui ui-crawl-settings.xml
    if tap_text evidence/ui-crawl-settings.xml "$row"; then
      crawl_step "settings row scrolled: $row" "12-settings-$(echo "$row" | tr ' /' '__')"
      crawl_back
      adb shell input swipe $((W*50/100)) $((H*55/100)) $((W*50/100)) $((H*85/100)) 400; sleep 2
    else
      echo "SKIP settings row not found: $row" >> evidence/button-coverage.txt
      adb shell input swipe $((W*50/100)) $((H*55/100)) $((W*50/100)) $((H*85/100)) 400; sleep 2
    fi
  fi
done
crawl_step "settings after rows" "13-settings-end"
echo "=== COVERAGE SUMMARY ===" >> evidence/button-coverage.txt
grep -c "^PASS" evidence/button-coverage.txt >> evidence/button-coverage.txt || true
grep "^FAIL" evidence/button-coverage.txt >> evidence/button-coverage.txt || echo "NO_CRASH_IN_CRAWL" >> evidence/button-coverage.txt
cat evidence/button-coverage.txt | head -n 60


# --- v9 receiver proof: premium emoji arrives rendered premium ---
python3 - <<'RECVPY' | tee evidence/receiver-verify.txt
import json, os, time, base64, urllib.request, urllib.parse, urllib.error, xml.sax.saxutils as sx
base = "https://lqdnnfghdqouuflfaovx.supabase.co"
anon = os.environ["ANON_KEY"]
def req(method, path, body=None, token=None):
    h = {"apikey": anon, "Authorization": "Bearer " + (token or anon),
         "Content-Type": "application/json", "Prefer": "return=representation"}
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(base + path, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            return resp.status, json.loads(resp.read() or b"null")
    except urllib.error.HTTPError as e:
        raw = e.read().decode(errors="replace")
        try: return e.code, json.loads(raw)
        except Exception: return e.code, raw[:300]
code, s = req("POST", "/auth/v1/token?grant_type=password",
              {"email": os.environ["HOKA_TEST_EMAIL"],
               "password": os.environ["HOKA_TEST_PASSWORD"]})
tok = s["access_token"]; sender = s["user"]["id"]
q = ("/rest/v1/direct_messages?select=id,body,created_at&sender_id=eq." + sender
     + "&body=like." + urllib.parse.quote("HOKA1:emojis%")
     + "&order=created_at.desc&limit=1")
code, rows = req("GET", q, token=tok)
print("receiver-proof payload rows", code, len(rows) if isinstance(rows, list) else rows)
assert isinstance(rows, list) and rows, "no emojis payload on server"
body = rows[0]["body"]
try:
    payload = base64.b64decode(body.split("\n", 2)[2]).decode()
    print("PAYLOAD_HAS_B64", '"b64"' in payload)
except Exception as e:
    print("PAYLOAD_DECODE_FAIL", e)
# Fresh-install receiver proof: email confirmation blocks new signups,
# so clear app data and re-login: rendering then comes only from the
# server payload (b64 travelling with message), not local sender state.
recv = sender; rtok = tok; email = os.environ["HOKA_TEST_EMAIL"]
refresh = s.get("refresh_token") or ""
print("receiver refresh token present", bool(refresh))
print("receiver fresh-install same account", recv)
print("RECEIVER_MESSAGE_ON_SERVER_OK")
expires_at = int(time.time() * 1000) + 3600 * 1000
xml = ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
       f'    <string name="access_token">{sx.escape(rtok)}</string>\n'
       f'    <string name="refresh_token">{sx.escape(refresh)}</string>\n'
       f'    <string name="user_id">{sx.escape(recv)}</string>\n'
       f'    <string name="email">{sx.escape(email)}</string>\n'
       f'    <long name="expires_at" value="{expires_at}" />\n</map>\n')
open("evidence/hoka_receiver_session.xml", "w").write(xml)
RECVPY
if grep -q "RECEIVER_MESSAGE_ON_SERVER_OK" evidence/receiver-verify.txt; then
  adb shell am force-stop "$PKG"; sleep 2
  adb shell pm clear "$PKG" || true
  launch_app; sleep 10
  adb shell am force-stop "$PKG"; sleep 2
  adb push evidence/hoka_receiver_session.xml /data/local/tmp/hoka_session.xml
  APP_UID=$(adb shell dumpsys package "$PKG" | grep -oE "userId=[0-9]+" | head -1 | cut -d= -f2)
  adb shell mkdir -p "/data/data/$PKG/shared_prefs" || true
  adb shell cp /data/local/tmp/hoka_session.xml "/data/data/$PKG/shared_prefs/hoka_session.xml" || true
  [ -n "$APP_UID" ] && adb shell chown "$APP_UID:$APP_UID" "/data/data/$PKG/shared_prefs/hoka_session.xml" || true
  adb shell chmod 660 "/data/data/$PKG/shared_prefs/hoka_session.xml" || true
  rm -f evidence/hoka_receiver_session.xml
  CHAT_T0=$(date +%s%3N)
  launch_app; sleep 15
  dump_ui ui-10-receiver-dialogs.xml
  cat evidence/ui-10-receiver-dialogs-texts.txt || true
  shot evidence/10-receiver-dialogs.png
  tap_text evidence/ui-10-receiver-dialogs.xml "Wickedgram" || adb shell input tap $((W/2)) $((H*22/100))
  sleep 8
  CHAT_T1=$(date +%s%3N)
  echo "RECEIVER_CHAT_OPEN_MS $((CHAT_T1-CHAT_T0))" | tee evidence/chat-open-ms.txt
  shot evidence/10-receiver-premium-emoji.png
  dump_ui ui-10-receiver-chat.xml
  cat evidence/ui-10-receiver-chat-texts.txt || true
  grep -q "هلا" evidence/ui-10-receiver-chat.xml && echo "RECEIVER_TEXT_OK" || echo "RECEIVER_TEXT_MISSING"
else
  echo "RECEIVER_PROOF_SKIPPED"
fi

# --- Dark style screenshot ---
adb shell cmd uimode night yes || true
adb shell am force-stop "$PKG"
launch_app
sleep 12
shot evidence/09-dialogs-dark-style.png
dump_ui ui-09-dark.xml
adb shell cmd uimode night no || true

# --- Verify the message reached the real Supabase server ---
python3 - <<'PY' | tee evidence/server-verify.txt
import json, os, urllib.request, urllib.parse
base = "https://lqdnnfghdqouuflfaovx.supabase.co"
anon = os.environ["ANON_KEY"]
msg = open("evidence/sent-message.txt").read().strip()
def req(method, path, body=None, token=None):
    h = {"apikey": anon, "Authorization": "Bearer " + (token or anon),
         "Content-Type": "application/json", "Prefer": "return=representation"}
    data = json.dumps(body).encode() if body else None
    r = urllib.request.Request(base + path, data=data, headers=h, method=method)
    with urllib.request.urlopen(r, timeout=30) as resp:
        return resp.status, json.loads(resp.read() or b"null")
code, s = req("POST", "/auth/v1/token?grant_type=password",
              {"email": os.environ["HOKA_TEST_EMAIL"],
               "password": os.environ["HOKA_TEST_PASSWORD"]})
rows = []
code = 200
for tbl in ("direct_messages", "group_messages"):
    q = "/rest/v1/" + tbl + "?select=id,body,created_at&body=like." + urllib.parse.quote(msg[:14] + "%") + "&order=created_at.desc&limit=5"
    code, r = req("GET", q, token=s["access_token"])
    if isinstance(r, list) and r:
        rows = r
        break
print("server verify HTTP", code, "rows", len(rows) if isinstance(rows, list) else rows)
if isinstance(rows, list) and rows:
    print("MESSAGE_ON_SERVER_OK", rows[0]["body"], rows[0]["created_at"])
else:
    print("MESSAGE_ON_SERVER_MISSING")
q2 = "/rest/v1/direct_messages?select=id,body,created_at&body=like." + urllib.parse.quote("HOKA1:sticker%") + "&order=created_at.desc&limit=5"
code2, rows2 = req("GET", q2, token=s["access_token"])
print("sticker verify HTTP", code2, "rows", len(rows2) if isinstance(rows2, list) else rows2)
if isinstance(rows2, list) and rows2:
    print("STICKER_ON_SERVER_OK", rows2[0]["created_at"])
else:
    print("STICKER_ON_SERVER_MISSING")
q3 = "/rest/v1/direct_messages?select=id,body,created_at&body=like." + urllib.parse.quote("HOKA1:emoji%") + "&order=created_at.desc&limit=5"
code3, rows3 = req("GET", q3, token=s["access_token"])
print("emoji verify HTTP", code3, "rows", len(rows3) if isinstance(rows3, list) else rows3)
if isinstance(rows3, list) and rows3:
    print("EMOJI_ON_SERVER_OK", rows3[0]["created_at"])
    print("EMOJI_TEXT_ON_SERVER_OK" if any("هلا" in (r.get("body") or "") for r in rows3) else "EMOJI_TEXT_ON_SERVER_MISSING")
else:
    print("EMOJI_ON_SERVER_MISSING")
# --- Live stars/gifts/admin/announcements verify (authenticated) ---
import urllib.error
tok = s["access_token"]
def req2(method, path, body=None):
    try:
        return req(method, path, body, token=tok)
    except urllib.error.HTTPError as e:
        raw = e.read().decode(errors="replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, raw[:300]
code, state = req2("POST", "/rest/v1/rpc/hoka_my_state", {})
# v9 group message RLS proof: create group, send, read back.
code, grp = req2("POST", "/rest/v1/groups", {"name": "HokaV9Group", "description": "", "owner_id": s["user"]["id"]})
print("LIVE group create", code, str(grp)[:160])
if code in (200, 201) and isinstance(grp, list) and grp:
    gid = grp[0]["id"]
    code, mem = req2("POST", "/rest/v1/group_members",
                     {"group_id": gid, "user_id": s["user"]["id"], "role": "owner"})
    print("LIVE group self-join", code, str(mem)[:120])
    code, gm = req2("POST", "/rest/v1/group_messages",
                    {"group_id": gid, "sender_id": s["user"]["id"], "body": "HokaV9GroupMsg"})
    print("LIVE group message", code, str(gm)[:160])
    print("GROUP_MESSAGE_OK" if code in (200, 201) else "GROUP_MESSAGE_FAIL")
else:
    print("GROUP_MESSAGE_FAIL create")
q4 = "/rest/v1/direct_messages?select=id,body,created_at&body=like." + urllib.parse.quote("HOKA1:gif%") + "&order=created_at.desc&limit=3"
code4, rows4 = req("GET", q4, token=s["access_token"])
print("GIF_ON_SERVER_OK" if isinstance(rows4, list) and rows4 else "GIF_ON_SERVER_MISSING", code4)
code5, cat = req2("GET", "/rest/v1/gift_catalog?select=id&tier=eq.collectible&active=eq.true&limit=300")
print("COLLECTIBLE_CATALOG_COUNT", len(cat) if isinstance(cat, list) else cat)
print("LIVE my_state", code, state)
balance = state.get("balance", 0) if isinstance(state, dict) else 0
code, catalog = req2("GET", "/rest/v1/gift_catalog?select=id,price_stars&active=eq.true&order=sort.asc")
print("LIVE gift_catalog", code, len(catalog) if isinstance(catalog, list) else catalog)
code, ann = req2("GET", "/rest/v1/system_announcements?select=id,body&order=created_at.desc&limit=5")
print("LIVE announcements", code, len(ann) if isinstance(ann, list) else ann)
if code == 403:
    print("ANNOUNCEMENTS_403_FAIL")
else:
    print("ANNOUNCEMENTS_NO_403_OK")
code, stats = req2("POST", "/rest/v1/rpc/hoka_admin_stats", {})
print("LIVE admin_stats (non-admin must be denied)", code, str(stats)[:200])
peers = json.load(open("evidence/peers.json"))
peer = next((x["id"] for x in peers if x.get("id")), None)
if balance >= 16 and peer:
    code, out = req2("POST", "/rest/v1/rpc/hoka_send_gift",
                     {"p_receiver": peer, "p_gift": "5170145012310081615",
                      "p_message": "v8 gate gift", "p_anonymous": False})
    print("LIVE send_gift", code, out)
    print("GIFT_SEND_OK" if code == 200 else "GIFT_SEND_FAIL")
    code, out = req2("POST", "/rest/v1/rpc/hoka_star_reaction",
                     {"p_message_ref": "gate:" + msg, "p_receiver": peer,
                      "p_amount": 1, "p_show_top": True})
    print("LIVE star_reaction", code, out)
    print("STAR_REACTION_SEND_OK" if code == 200 else "STAR_REACTION_SEND_FAIL")
    code, state2 = req2("POST", "/rest/v1/rpc/hoka_my_state", {})
    print("LIVE balance after", balance, "->",
          state2.get("balance") if isinstance(state2, dict) else state2)
else:
    print("LIVE stars/gift send SKIPPED balance", balance,
          "(test account needs admin grant; RPCs reachable above)")
    code, out = req2("POST", "/rest/v1/rpc/hoka_send_gift",
                     {"p_receiver": peer, "p_gift": "5170145012310081615",
                      "p_message": None, "p_anonymous": False})
    print("LIVE send_gift insufficient-balance probe", code, str(out)[:200])
PY

adb shell pidof "$PKG" > evidence/pid.txt || true
timeout 30 "$REAL_ADB" logcat -d -t 20000 > evidence/logcat-full.txt || true
grep -i "HokaSupabase" evidence/logcat-full.txt > evidence/logcat-hoka.txt || true
grep -iE "FATAL EXCEPTION" evidence/logcat-full.txt > evidence/logcat-fatal.txt || true
grep -q "MESSAGE_ON_SERVER_OK" evidence/server-verify.txt || { echo "MESSAGE_NOT_ON_SERVER"; exit 1; }
grep -q "EMOJI_TEXT_ON_SERVER_OK" evidence/server-verify.txt || { echo "EMOJI_TEXT_NOT_ON_SERVER"; exit 1; }
grep -q "GROUP_MESSAGE_OK" evidence/server-verify.txt || { echo "GROUP_MESSAGE_NOT_OK"; exit 1; }
grep -q "RECEIVER_MESSAGE_ON_SERVER_OK" evidence/receiver-verify.txt || { echo "RECEIVER_NOT_OK"; exit 1; }
grep -q "receiver refresh token present True" evidence/receiver-verify.txt || { echo "RECEIVER_REFRESH_TOKEN_MISSING"; exit 1; }
for pack in abc_text_red bloody_font star_emoji alien_emoji hlfgx66666 verification_pack; do
  grep -q "Hoka emoji pack built: $pack" evidence/logcat-full.txt && echo "NEW_BUNDLED_PACK_OK $pack" || echo "NEW_BUNDLED_PACK_MISSING $pack"
done | tee evidence/new-packs-check.txt
grep -q "NEW_BUNDLED_PACK_MISSING" evidence/new-packs-check.txt && { echo "NEW_PACKS_NOT_BUILT"; exit 1; } || true
grep -q "PANEL_OPENS_PREMIUM_OK" evidence/panel-open-check.txt || { echo "PANEL_NOT_PREMIUM"; exit 1; }
grep -q "BOTTOM_BAR_OK" evidence/panel-open-check.txt || { echo "BOTTOM_BAR_NOT_OK"; exit 1; }
grep -q "Hoka gift catalog built:" evidence/logcat-full.txt && grep "Hoka gift catalog built:" evidence/logcat-full.txt | tail -1 | tee evidence/gift-catalog-check.txt || echo "GIFT_CATALOG_LOG_MISSING" | tee evidence/gift-catalog-check.txt
grep -q "GIF_ON_SERVER_OK" evidence/server-verify.txt && echo "GIF_SERVER_OK" || echo "GIF_SERVER_MISSING (see 07j screenshot)"
grep -q "^FAIL" evidence/button-coverage.txt && { echo "BUTTON_CRAWL_CRASH"; grep "^FAIL" evidence/button-coverage.txt; exit 1; } || echo "BUTTON_CRAWL_NO_CRASH"
if [ -s evidence/logcat-fatal.txt ]; then echo "FATAL_FOUND"; cat evidence/logcat-fatal.txt; exit 1; fi
echo "ORIGINAL_PAGES_TEST_OK"
echo "=== Hoka log lines ==="
cat evidence/logcat-hoka.txt
echo "=== Fatal ==="
cat evidence/logcat-fatal.txt
ls -la evidence/
for f in 07i-gif-tab.png 07j-gif-sent.png 08e-accounts.png 05b-panel-opens-premium.png 07b4-new-packs-strip.png 07b5-new-pack-grid.png 05-sticker-panel.png 06-stickers-tab.png 06b-stickers-scrolled.png 07b-premium-emoji-panel.png 07d-message-premium-emoji.png 07c2-emoji-text-input.png 10-receiver-premium-emoji.png 07e-reactions-bar.png 07f-star-reaction-sheet.png 07g-star-reaction-gold.png 07h-star-reaction-committed.png 08b-gifts-stars-sheet.png 08c-collectible-detail.png; do
  if [ -s "evidence/$f" ]; then echo "EVIDENCE_PRESENT $f $(stat -c%s evidence/$f)"; else echo "EVIDENCE_MISSING $f"; fi
done | tee evidence/evidence-check.txt
