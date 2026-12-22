#!/bin/bash
# Installs the app on the emulated phone, runs it with the test head and fails if it crashes.
set -e
python3 tools/make_test_head.py /tmp/head.glb; pip install -q pillow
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
adb logcat -d | grep -E "AndroidRuntime|FATAL|vrmcamera.*(Exception|Error)|libc *: Fatal|GL error" | head -40 || true
adb shell pidof $A || { echo "THE APP IS NOT RUNNING"; adb logcat -d | tail -150; exit 1; }
