#!/bin/bash
# Installs the app on the emulated phone, runs it with the test head and fails if it crashes.
set -e
python3 tools/make_test_head.py /tmp/head.glb; timeout 120 pip install -q pillow av
A=app.vrmcamera; D=/sdcard/Android/data/$A/files
adb install -g /tmp/emulator.apk; adb logcat -c
shot() { adb exec-out screencap -p > /tmp/s.png; python3 -c "
from PIL import Image; import base64
i=Image.open('/tmp/s.png').convert('RGB'); i.thumbnail((360,800)); i.save('/tmp/s.jpg',quality=55); b=base64.b64encode(open('/tmp/s.jpg','rb').read()).decode()
[print('SHOT$1',b[k:k+3000]) for k in range(0,len(b),3000)]"; }
adb shell am start -W -n $A/.MainActivity; sleep 12; shot A
adb shell am force-stop $A; adb push /tmp/head.glb $D/head.glb
adb shell am start -W -n $A/.MainActivity --ez demo true; sleep 15; shot B
adb shell input keyevent HOME; sleep 2; adb shell am start -W -n $A/.MainActivity; sleep 6; shot C
# record six seconds, then look at the finished file
adb shell am force-stop $A; adb shell am start -W -n $A/.MainActivity --ez demo true --ei record 16; sleep 18; shot D; sleep 17
adb shell ls -la /sdcard/DCIM/AvatarCamera; F=$(adb shell ls /sdcard/DCIM/AvatarCamera | tr -d '\r' | tail -1); adb pull "/sdcard/DCIM/AvatarCamera/$F" /tmp/v.mp4
python3 tools/check_video.py /tmp/v.mp4 /tmp/v.png; adb() { [ "$1" = exec-out ] && cat /tmp/v.png || command adb "$@"; }; shot E; unset -f adb
echo LOGSOUND; adb logcat -d -s AVATAR | tail -45 | cut -c20-; # two avatars, each with its own size, that survive a restart; then back to the first one
adb logcat -c; adb shell am force-stop $A; adb shell am start -W -n $A/.MainActivity --ez demo true --ez twin true; sleep 14; shot F
adb shell am force-stop $A; adb shell am start -W -n $A/.MainActivity --ez demo true; sleep 11; shot G
adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1 || true; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1 || true
P=$(python3 -c "
import re; t=open('/tmp/u.xml').read(); m=re.search(r'text=\"Avatar 1\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',t); a=list(map(int,m.groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2)") && adb shell input tap $P && sleep 5 && shot H || echo "could not tap the first avatar"
adb logcat -d | grep -E "AndroidRuntime|FATAL|vrmcamera.*(Exception|Error)|libc *: Fatal|GL error" | head -40 || true
adb shell pidof $A || { echo "THE APP IS NOT RUNNING"; adb logcat -d | tail -150; exit 1; }
