#!/bin/bash
# Installs the app on the emulated phone, runs it with the test head and fails if it crashes.
set -e
python3 tools/make_test_head.py /tmp/head.glb; timeout 120 pip install -q pillow av numpy
A=app.yipsnap; D=/sdcard/Android/data/$A/files
adb shell settings put global hide_error_dialogs 1; adb install -g /tmp/emulator.apk; adb logcat -c
shot() { adb exec-out screencap -p > /tmp/s.png; python3 -c "
from PIL import Image; import base64
i=Image.open('/tmp/s.png').convert('RGB'); i.thumbnail((360,800)); i.save('/tmp/s.jpg',quality=55); b=base64.b64encode(open('/tmp/s.jpg','rb').read()).decode()
[print('SHOT$1',b[k:k+3000]) for k in range(0,len(b),3000)]"; }
adb shell am start -W -n $A/app.vrmcamera.MainActivity; sleep 12; shot A
adb shell am force-stop $A; adb push /tmp/head.glb $D/head.glb
adb shell am start -W -n $A/app.vrmcamera.MainActivity --ez demo true --ez ear true; sleep 15; shot B
echo "EAR $(adb logcat -d -s AVATAR | tail -1 | grep -o 'ear .* last')"
# record six seconds, then look at the finished file
adb shell am force-stop $A; adb shell am start -W -n $A/app.vrmcamera.MainActivity --ez demo true --ez hd true --ei wait 10 --ei record 14; sleep 13; shot C; sleep 14; shot D; sleep 17
adb shell ls -la /sdcard/DCIM/YipSnap; F=$(adb shell ls /sdcard/DCIM/YipSnap | tr -d '\r' | tail -1); adb pull "/sdcard/DCIM/YipSnap/$F" /tmp/v.mp4
python3 tools/check_video.py /tmp/v.mp4 /tmp/v.png; adb() { [ "$1" = exec-out ] && cat /tmp/v.png || command adb "$@"; }; shot E; unset -f adb
echo LOGSOUND; adb logcat -d -s AVATAR | tail -45 | cut -c20-; # the avatar on a clip of a real face that is stored sideways, as phones do
timeout 150 pip install -q scikit-image imageio-ffmpeg; python3 tools/make_test_clip.py /tmp/clip.mp4; adb push /tmp/clip.mp4 $D/clip.mp4
adb logcat -c; adb shell am force-stop $A; adb shell am start -W -n $A/app.vrmcamera.MainActivity --ez auto true --ez hd false --ez clip true; sleep 4; shot F; for i in $(seq 80); do sleep 5; adb logcat -d -s AVATAR | tail -1 | grep -q 'making' && break; done; sleep 3; shot G
echo "CLIP $(adb logcat -d -s AVATAR | tail -1 | grep -o 'last .*')"
F=$(adb shell ls /sdcard/DCIM/YipSnap | tr -d '\r' | grep clip | tail -1); adb pull "/sdcard/DCIM/YipSnap/$F" /tmp/c.mp4; python3 tools/check_video.py /tmp/c.mp4 /tmp/v.png 85
adb() { [ "$1" = exec-out ] && cat /tmp/v.png || command adb "$@"; }; shot H; unset -f adb
# every panel of the new screen, and the list of videos
adb shell am force-stop $A; adb shell am start -W -n $A/app.vrmcamera.MainActivity --ez demo true --ez tour true --ei wait 3; sleep 16; shot I; sleep 8; shot J; sleep 8; shot K; sleep 8; shot L; sleep 9; shot M; sleep 9; shot N
echo "LIST $(adb logcat -d -s VIDEOS | tail -1), files: $(adb shell ls /sdcard/DCIM/YipSnap | wc -l)"
# real touches: drag a slider, type a number, pull the panel down
adb shell am force-stop $A; adb shell am start -W -n $A/app.vrmcamera.MainActivity --ez demo true --ez twin true; sleep 14
at() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | python3 -c "
import sys,re
for n in re.findall(r'<node [^>]*>',sys.stdin.read()):
    if 'content-desc=\"$1\"' in n or ' text=\"$1\"' in n: a=list(map(int,re.findall(r'\d+',re.search(r'bounds=\"([^\"]*)',n)[1]))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break"; }
P=$(at Fit); echo "TOUCH fit $P"; adb shell input tap $P; sleep 3; S=$(at Size); N=$(at "Size, exact number"); C=$(at Close); echo "TOUCH size $S number $N close $C"
set -- $S; adb shell input swipe $1 $2 $(($1+150)) $2 6000 & sleep 3; shot O; wait; sleep 1; echo "TOUCH after drag $(adb shell cat /sdcard/u.xml | wc -c)"
adb shell input tap $N; sleep 2; adb shell input text 111; sleep 1; shot P; adb shell input keyevent 66; sleep 2; shot Q
set -- $C; adb shell input swipe 400 $2 420 $(($2+500)) 300; sleep 2; shot R; [ -z "$(at Close)" ] && echo "TOUCH panel closed" || echo "TOUCH PANEL STILL OPEN"
# each avatar keeps its own sliders; copying and replacing the file
size() { adb shell input tap $(at Fit); sleep 3; at Fit >/dev/null; adb shell cat /sdcard/u.xml | grep -o 'text="[^"]*"[^>]*content-desc="Size, exact number"' | cut -d'"' -f2; adb shell input tap $(at Fit); sleep 2; }
avatars() { adb shell input tap $(at "Avatar: $1. Change"); sleep 3; }
echo "OWN second $(size)"
avatars Second; adb shell input tap $(at "Avatar 1"); sleep 6; shot S; adb shell input tap $(at Close); sleep 2; echo "OWN first $(size)"
avatars "Avatar 1"; P=$(at "Avatar 1, in use"); adb shell input swipe $P $P 1200; sleep 2; shot T; adb shell input tap $(at "Copy settings from…"); sleep 2; adb shell input tap $(at Second | tail -1); sleep 2; shot U
B=$(at Copy); [ -z "$B" ] && B=$(at COPY); adb shell input tap $B; sleep 3; adb shell input tap $(at Close); sleep 2; echo "OWN first after copying $(size)"
adb shell am force-stop $A; adb shell am start -W -n $A/app.vrmcamera.MainActivity --ez demo true --ez swap true; sleep 14; echo "OWN first after a new file $(size)"; adb shell input tap $(at Fit); sleep 3; shot V
echo "OWN $(adb shell run-as $A ls -la files/avatars 2>&1 | tr '\n' ' ')"
# the name and icon as the phone shows them
adb shell am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$A || true; sleep 5; shot W
adb logcat -d | grep -E "AndroidRuntime|FATAL|(vrmcamera|yipsnap).*(Exception|Error)|libc *: Fatal|GL error" | head -40 || true
adb shell pidof $A || { echo "THE APP IS NOT RUNNING"; adb logcat -d | tail -150; exit 1; }
