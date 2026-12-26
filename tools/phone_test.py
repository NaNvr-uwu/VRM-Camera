"""The tests on the emulated phone. Every test is one step of the build:
  python3 tools/phone_test.py 1        runs test 1
  python3 tools/phone_test.py results  writes the table with all results
  python3 tools/phone_test.py pictures prints the test pictures into the log (lines "SHOT all base64", together one picture)
The names below are also the names of the steps in .github/workflows/android.yml."""
import base64, functools, glob, io, json, os, re, subprocess, sys, time

APP = 'app.yipsnap'
FILES = f'/sdcard/Android/data/{APP}/files'
VIDEOS = '/sdcard/DCIM/YipSnap'
OUT = '/tmp/test-pictures'
RESULTS = '/tmp/test-results'
NAMES = {
    1: 'The app opens and shows the test avatar',
    2: 'Record a video, check picture and sound',
    3: 'Put the avatar on an existing video',
    4: 'Open every panel and play a video',
    5: "Every saved video is in the app's list",
    6: 'Drag a slider, type a number, close the panel',
    7: 'Each avatar keeps its own sliders, and copying works',
    8: 'Replacing an avatar file keeps its sliders',
    9: 'Name, icon and version are right',
    10: 'Take a picture and find it in the gallery',
    11: 'Put the avatar on a photo from the phone',
    12: 'Select several items in the gallery, share and delete them',
    13: 'Focus, exposure and colours of the camera',
    14: 'Room light: Off, Simple and Dynamic change the avatar as they should',
    15: 'The heat test runs through and puts everything back',
    16: 'Change the avatar of an open file and choose whether adjustments stay',
    17: 'Every panel has the same size, and its list scrolls without moving a slider',
    18: 'Zoom with the slider, also while recording',
    19: 'Pause a recording, change things and go on in the same video',
    20: 'Style: take glasses off, add a skin, save a look',
    21: "Shape: move the avatar's own shapes and keep them in a look",
    22: 'Add an avatar from an FBX and a VRM file',
}
say = functools.partial(print, flush=True)


class Wrong(Exception):
    """What went wrong, in plain words."""


now = ['starting']


def doing(what):
    """Says what comes next; if it goes wrong, the report names it."""
    now[0] = what
    say(f'\n> {what}')


def need(ok, wrong, good=''):
    """Stops the test if something is not as it should be; otherwise ticks it off."""
    if not ok:
        raise Wrong(wrong)
    if good:
        say(f'  ✓ {good}')


# ---------- talking to the phone ----------
def adb(*args, binary=False, check=True):
    r = subprocess.run(['adb', *map(str, args)], capture_output=True, timeout=120)
    if check and r.returncode:
        raise Wrong(f'the phone refused "{" ".join(map(str, args))[:120]}": {(r.stderr or r.stdout).decode(errors="replace").strip()[-300:]}')
    return r.stdout if binary else r.stdout.decode(errors='replace').replace('\r', '')


def shell(command, check=True):
    return adb('shell', command, check=check)


def clear_the_way():
    """The slow emulated phone sometimes says that another app, such as its home screen, is not responding. That covers our app, so close the other one."""
    for app in set(re.findall(r'Application Not Responding: ([\w.]+)', shell('dumpsys window windows', check=False))):
        need(app != APP, 'the phone says that YipSnap is not responding')
        say(f'Closed another app that did not respond: {app}')
        shell(f'am force-stop {app}', check=False)


def start(**extras):
    """Closes the app and starts it again. The extras switch on the app's own test helpers."""
    clear_the_way()
    shell(f'am force-stop {APP}')
    words = ''.join(f' --e{"z" if isinstance(v, bool) else "i"} {k} {str(v).lower()}' for k, v in extras.items())
    out = shell(f'am start -W -n {APP}/.MainActivity{words}')
    need('Error' not in out, f'the app did not start: {out.strip()[-300:]}')


def log(tag):
    """The last line the app wrote under this name."""
    lines = [l for l in adb('logcat', '-d', '-s', tag).splitlines() if l and not l.startswith('---')]
    return lines[-1] if lines else ''


def picture(name):
    """Takes a picture of the screen and keeps it."""
    from PIL import Image
    p = Image.open(io.BytesIO(adb('exec-out', 'screencap', '-p', binary=True))).convert('RGB')
    keep(p, name)
    return p


def keep(p, name):
    os.makedirs(OUT, exist_ok=True)
    p.convert('RGB').save(f'{OUT}/{name}.jpg', quality=80)
    say(f'Picture: {name}.jpg')


def screen():
    """Everything on the screen that has a text or a spoken name. Reading it takes 3 to 5 seconds, so read once and use the answer for everything."""
    import xml.etree.ElementTree as E
    for _ in range(4):
        text = shell('rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml > /dev/null 2>&1; cat /sdcard/u.xml', check=False)
        try:
            nodes = [n.attrib for n in E.fromstring(text[text.index('<?xml'):].encode()).iter('node')]
        except (ValueError, E.ParseError):
            clear_the_way()
            time.sleep(1)
            continue
        for n in nodes:
            n['box'] = tuple(map(int, re.findall(r'-?\d+', n['bounds'])))
        return nodes
    raise Wrong('the screen could not be read')


def look(name, nodes, kind=''):
    """Finds something in what was read from the screen, by its text or spoken name; a * at the end stands for any ending."""
    fits = (lambda t: t.startswith(name[:-1])) if name.endswith('*') else (lambda t: t == name)
    return next((n for n in nodes if (fits(n['text']) or fits(n['content-desc'])) and n['class'].endswith(kind)), None)


def wait_for(*names, seconds=25):
    """Reads the screen until all these names are on it, and returns what was read."""
    end = time.time() + seconds
    while True:
        nodes = screen()
        missing = [n for n in names if not look(n, nodes)]
        if not missing:
            return nodes
        need(time.time() < end, f'"{missing[0]}" is not on the screen')
        clear_the_way()
        time.sleep(1)


def tap(name, nodes, hold=False, pause=1.5):
    """Taps something at the place where it was when the screen was read."""
    n = look(name, nodes)
    need(n, f'"{name}" is not on the screen')
    a, b, c, d = n['box']
    x, y = (a + c) // 2, (b + d) // 2
    shell(f'input swipe {x} {y} {x} {y} 1200' if hold else f'input tap {x} {y}')
    say(f'{"Held" if hold else "Tapped"} "{name}"')
    time.sleep(pause)


def ready(avatar='Avatar: *'):
    """Waits until the camera picture is there and an avatar is loaded. Returns the main screen; its buttons never move."""
    nodes = wait_for(avatar, 'Fit', seconds=60)
    time.sleep(3)
    return nodes


def size(nodes):
    return float(look('Size, exact number', nodes)['text'])


def type_size(number, nodes):
    tap('Size, exact number', nodes)
    shell(f'input text {number}')
    time.sleep(1)


def saved(kind):
    """The files of this kind that the app has saved."""
    there = shell(f'[ -d {VIDEOS} ] && echo yes', check=False).strip()
    return sorted(f for f in shell(f'ls {VIDEOS}', check=False).split() if f.endswith(kind)) if there else []


def videos():
    return saved('.mp4')


def saved_picture(before):
    """Waits for a new saved picture and looks at it closely."""
    from PIL import Image
    import numpy as np
    end = time.time() + 90
    while not (new := [p for p in saved('.jpg') if p not in before]):
        need(time.time() < end, f'no picture was saved. {log("AVATAR")[-300:]}')
        time.sleep(2)
    time.sleep(3)
    p = Image.open(fetch(new[-1], '/tmp/picture.jpg'))
    p.load()
    say(f'Picture: {p.width} x {p.height}')
    need(not p.getexif(), f'the picture carries hidden notes: {dict(p.getexif())}', 'the picture carries no hidden notes, such as a place')
    need(p.width < p.height, 'the picture is not upright', 'the picture is upright')
    g = np.asarray(p.convert('L'), float)
    need(g.mean() > 12 and g.std() > 4, 'the picture is black or empty', 'the picture is not empty')
    return p


def fetch(name, to):
    adb('pull', f'{VIDEOS}/{name}', to)
    return to


def waits(p, what):
    """Looks whether the progress screen covers everything: its plain background instead of the camera picture. Only by the picture, because the screen cannot be read while it changes."""
    w, h = p.size
    for x, y in ((.06, .15), (.94, .15), (.06, .6), (.94, .6)):
        c = p.getpixel((int(w * x), int(h * y)))
        need(all(abs(a - b) < 14 for a, b in zip(c, (43, 29, 36))), f'the progress screen does not cover the picture while {what}: colour {c} at {x}, {y}')
    say(f'  ✓ the progress screen shows while {what}')


def closed():
    """After saving, the preview has to be gone and the camera back."""
    nodes = wait_for('Your gallery', 'Fit', seconds=40)
    need(not look('Back to camera', nodes) and not look('Save*', nodes, 'Button'), 'the preview is still open after saving', 'the preview closed by itself')
    return nodes


# ---------- the tests ----------
def test1():
    """Checks that the app installs and starts, shows the test avatar over the camera picture, and that the live microphone hears something."""
    from check_video import shows_test_head
    doing('installing the app and starting it for the first time')
    adb('install', '-g', '/tmp/apps/emulator.apk')
    start()
    nodes = wait_for('Add avatar', seconds=60)
    picture('1a-first-start')
    tap('Add avatar', nodes); nodes = wait_for('Add an avatar', 'Choose file'); picture('1a-add'); tap('Close', nodes)
    say('  ✓ the first avatar starts with what kind of file is needed')
    doing('loading the test avatar')
    adb('push', '/tmp/head.glb', f'{FILES}/head.glb')
    start(demo=True, ear=True)
    ready()
    time.sleep(8)
    need(shows_test_head(picture('1b-test-avatar')), 'the test avatar is not visible', 'the test avatar is visible')
    doing('checking the live microphone')
    heard = re.search(r' ear (\d+) (.*?) voice ', log('AVATAR'))
    need(heard and int(heard[1]) > 0 and heard[2] == 'null', f'the live microphone does not work: {heard and heard[0]}', 'the live microphone hears something')
    return 'avatar visible, live microphone hears'


def test2():
    """Records about 14 seconds with the avatar. Checks that the file is saved, long enough, not black, has sound and shows the avatar."""
    from check_video import check, shows_test_head
    doing('recording a video')
    before = videos()
    start(demo=True, hd=True, wait=10, record=14)  # starts recording by itself after 8 s and a countdown of 10 s
    time.sleep(13); picture('2a-countdown')
    time.sleep(14); picture('2b-recording')
    end = time.time() + 60
    while not (new := [v for v in videos() if v not in before]):
        need(time.time() < end, f'no video was saved. {log("AVATAR")[-300:]}')
        time.sleep(2)
    time.sleep(4)
    doing('looking inside the recorded video')
    frames = check(fetch(new[-1], '/tmp/recording.mp4'), 6)
    keep(frames[len(frames) // 2], '2c-from-the-recording')
    need(shows_test_head(frames[len(frames) // 2]), 'the avatar is missing in the recorded video', 'the avatar is in the recorded video')
    return 'picture, sound and avatar are in the video'


def test3():
    """Puts the avatar on a ready-made sideways video of a face that is covered for a while. Checks that a progress screen shows, that the preview closes by itself, and that the result is saved, upright, has picture and sound, and is blurred while the face is covered."""
    from check_video import check, detail
    doing('making the test clip and opening it in the app')
    before = videos()
    subprocess.run([sys.executable, 'tools/make_test_clip.py', '/tmp/clip.mp4'], check=True, timeout=240)
    adb('push', '/tmp/clip.mp4', f'{FILES}/clip.mp4')
    start(auto=True, hd=False, clip=True)
    end = time.time() + 40
    while True:  # the app opens the clip about 5 seconds after its start
        time.sleep(2); p = picture('3a-opening')
        try:
            waits(p, 'the clip is opened'); break
        except Wrong:
            if time.time() > end or 'face in' in log('AVATAR'): raise
    doing('waiting until the app has put the avatar on the clip')
    began = time.time(); told = 0; seen = False
    while 'making' not in (line := log('AVATAR')):
        if 'clip failed' in line:
            raise Wrong('the video could not be made: ' + line[line.index('clip failed'):][:300])
        need(time.time() < began + 480, 'the video was not finished after 8 minutes')
        if time.time() - began > told + 30:
            told += 30; say(f'Still working, {told} s so far (usually about 2 minutes)')
        if not seen and 'face in' in line:  # the preview stays for 6 seconds, then the test helper saves
            seen = True; picture('3b-preview'); time.sleep(9); p = picture('3c-making')
            if 'making' not in log('AVATAR'): waits(p, 'the video is made')
            continue
        time.sleep(2)
    doing('looking inside the finished video')
    time.sleep(3); picture('3d-finished')
    say(line[line.index(' last ') + 1:])
    new = [v for v in videos() if v not in before]
    need(new, 'the finished video was not saved', 'the finished video was saved')
    closed()
    frames = check(fetch(new[-1], '/tmp/clip-done.mp4'), 3.5)
    keep(frames[20], '3e-face-visible'); keep(frames[60], '3f-face-covered')
    found = re.search(r'face in (\d+) of (\d+)', line)
    need(found and int(found[1]) >= 60, f'the face was found too rarely: {found and found[0]}', 'the face was found')
    need(frames[0].width < frames[0].height, 'the sideways video was not turned upright', 'the sideways video is upright')
    # The face in the test clip is covered in pictures 35 to 85. There the app has to blur, so nobody shows by accident.
    clear, hidden = detail(frames[20]), detail(frames[60])
    say(f'Fine detail: {clear:.1f} with the face visible, {hidden:.1f} with the face lost')
    need(hidden < clear / 3, 'the picture was not blurred while the face was lost', 'blurred while the face was lost')
    return f'{found[0]} pictures, blurred while the face was lost'


def test4():
    """Taps through Fit, Face, Light, Settings, Avatars and Your gallery, and plays a video. Checks that each one shows what belongs there."""
    import numpy as np
    start(demo=True, wait=3)
    home = ready()
    for n, (button, inside) in enumerate((('Fit', 'Size'), ('Face', 'Brows up'), ('Light', 'Strength'), ('Settings', 'Quality*'))):
        doing(f'opening {button}')
        tap(button, home)
        nodes = wait_for(inside, 'Close')
        say(f'  ✓ {button} shows "{inside.strip("*")}"')
        if button == 'Face':
            tap('Mouth', nodes)
            nodes = wait_for('Mouth open', 'Close')
            say('  ✓ its part Mouth shows "Mouth open"')
        picture(f'4{"abcd"[n]}-{button.lower()}')
        tap('Close', nodes)
    doing('opening Avatars')
    tap('Avatar: *', home); nodes = wait_for('Avatars', 'Close'); picture('4e-avatars'); tap('Close', nodes)
    say('  ✓ Avatars opens')
    doing('opening Your gallery and playing the first video')
    tap('Your gallery', home); time.sleep(2); picture('4f-gallery')
    shell('input tap 180 580')  # the first video; the names of the small pictures cannot be read from outside
    time.sleep(4)
    shots = [picture(f'4{k}-playing') for k in 'ghi']  # about a second apart
    shell('input tap 540 1200'); time.sleep(2)  # pauses it: the screen can only be read while the video stands still
    wait_for('Share')
    say('  ✓ the video opens')
    middle = (200, 600, 880, 1700)
    a, b, c = (np.asarray(p.crop(middle), float) for p in shots)
    change = max(np.abs(a - b).mean(), np.abs(b - c).mean())
    say(f'Change between the pictures: {change:.1f}')
    need(change > .5, 'the video does not play, its picture stands still', 'the video plays')
    return 'Fit, Face, Light, Settings, Avatars and Your gallery'


def test5():
    """Makes ten short recordings in a row. Then compares the videos saved on the phone with the number the app lists. Fails if one is missing."""
    doing('making ten short recordings in a row')
    before = len(videos())
    start(demo=True, rounds=10)
    end = time.time() + 240
    while not (done := re.search(r'done, (\d+) saved', log('ROUNDS'))):
        need(time.time() < end, f'the ten recordings were not finished after 4 minutes. {log("AVATAR")[-300:]}')
        time.sleep(3)
    need(int(done[1]) == 10, f'only {done[1]} of 10 recordings were saved. {log("AVATAR")[-300:]}', 'ten recordings were saved')
    need(len(videos()) == before + 10, f'10 recordings were saved, but {len(videos()) - before} new files are on the phone')
    home = ready()
    doing('opening Your gallery')
    tap('Your gallery', home)
    time.sleep(3)
    picture('5-list')
    doing('comparing the list with the files on the phone')
    line = log('VIDEOS')  # the app writes down how many videos it lists
    listed = re.search(r'(\d+) in the list', line)
    need(listed, 'the app did not say how many videos it lists')
    listed, files = int(listed[1]), videos()
    say(f'On the phone: {len(files)}, in the app: {listed}')
    need(files, 'there is no video on the phone, because no earlier test saved one')
    need(len(files) == listed, f'{len(files)} videos are on the phone, but the app lists {listed}', 'every video on the phone is in the list')
    return f'{listed} of {len(files)} videos listed'


def test6():
    """Drags the Size slider with a finger, types a number, and pulls the panel down to close it. Checks the number after each step."""
    doing('adding a second avatar with size 140')
    start(demo=True, twin=True)  # adds a second avatar called "Second" with size 140
    home = ready('Avatar: Second. Change')
    tap('Fit', home)
    nodes = wait_for('Size, exact number', 'Close')
    before = size(nodes)
    need(before == 140, f'the size should start at 140, but it is {before:g}')
    doing('dragging the Size slider from 140 to 80')
    a, b, c, d = look('Size', nodes, 'SeekBar')['box']
    edge = 37  # the slider's own margin, 14 dp on this phone
    at = lambda v: int(a + edge + (c - a - 2 * edge) * (v - 60) / 100)  # the slider goes from 60 to 160
    drag = subprocess.Popen(['adb', 'shell', f'input swipe {at(140)} {(b + d) // 2} {at(80)} {(b + d) // 2} 5000'])
    time.sleep(3); picture('6a-dragging')
    drag.wait(60); time.sleep(1)
    nodes = wait_for('Size, exact number')
    after = size(nodes)
    say(f'Dragged from 140 towards 80, now at {after:g}')
    need(abs(after - 80) <= 6, f'the slider was dragged to 80, but the size is {after:g}', 'the slider follows the finger')
    doing('typing 111 as the size')
    type_size(111, nodes); picture('6b-typing')
    shell('input keyevent 66'); time.sleep(2)
    nodes = wait_for('Size, exact number', 'Close')
    need(size(nodes) == 111, f'111 was typed, but the size is {size(nodes):g}', 'the typed number counts')
    picture('6c-typed')
    doing('pulling the panel down')
    x1, y1, x2, y2 = look('Close', nodes)['box']
    shell(f'input swipe 400 {(y1 + y2) // 2} 420 {(y1 + y2) // 2 + 500} 300'); time.sleep(2)
    picture('6d-closed')
    need(not look('Close', screen()), 'the panel did not close when it was pulled down', 'the panel closed')
    return 'dragged, typed and pulled down'


def use(name, home):
    """Switches to this avatar."""
    tap('Avatar: *', home)
    nodes = wait_for('Avatars', 'Close')
    if not look(f'{name}, in use', nodes):
        tap(name, nodes, pause=4)
    tap('Close', nodes)


def open_fit(name, home):
    """Opens Fit, makes sure that it belongs to this avatar and returns what it shows."""
    tap('Fit', home)
    return wait_for(f'Saved for {name}', 'Size, exact number', 'Close')


def size_of(name, home):
    nodes = open_fit(name, home)
    tap('Close', nodes)
    say(f'Size of {name}: {size(nodes):g}')
    return size(nodes)


def test7():
    """Gives two avatars different sizes and switches between them. Then copies the settings from one to the other."""
    start(demo=True)
    home = ready()
    doing('reading the size of the first avatar')
    use('Avatar 1', home)
    first = size_of('Avatar 1', home)
    wanted = 120 if first != 120 else 130
    doing('changing the size of the second avatar')
    use('Second', home)
    nodes = open_fit('Second', home)
    type_size(wanted, nodes); shell('input keyevent 66'); time.sleep(2)
    tap('Close', nodes)
    doing('switching between the avatars')
    use('Avatar 1', home)
    need(size_of('Avatar 1', home) == first, "the first avatar's size changed together with the second", 'the first avatar keeps its own size')
    use('Second', home)
    need(size_of('Second', home) == wanted, 'the second avatar lost its size', 'the second avatar keeps its own size')
    doing('copying the settings from the second avatar to the first')
    use('Avatar 1', home)
    tap('Avatar: *', home); panel = wait_for('Avatar 1, in use', 'Close'); picture('7a-avatars')
    tap('Avatar 1, in use', panel, hold=True); picture('7b-menu')
    tap('Copy settings from…', wait_for('Copy settings from…'))
    tap('Second', wait_for('Copy to Avatar 1 from', 'Second')); picture('7c-question')
    nodes = wait_for('Replace the settings of Avatar 1?')
    tap('Copy' if look('Copy', nodes) else 'COPY', nodes)
    tap('Close', panel)
    need(size_of('Avatar 1', home) == wanted, 'the settings were not copied', 'the settings were copied')
    return 'own sizes kept, copying works'


def heads():
    """When each avatar file was last written."""
    return shell(f"su 0 sh -c 'stat -c %Y:%n /data/data/{APP}/files/avatars/*.glb'").split()


def test8():
    """Replaces the file of an avatar. Checks that the new file is there and its sliders stayed. Android's file picker is not part of this."""
    from check_video import shows_test_head
    start(demo=True)
    home = ready()
    doing('reading the size of the first avatar')
    use('Avatar 1', home)
    before, files = size_of('Avatar 1', home), heads()
    doing('replacing the file of the first avatar')
    start(demo=True, swap=True)  # replaces the file of the avatar in use after 6 s; Android's file picker is not part of this
    ready()
    end = time.time() + 40
    while heads() == files:
        need(time.time() < end, 'the avatar file was not replaced')
        time.sleep(2)
    time.sleep(3)
    need(len(heads()) == len(files), 'replacing the file changed the number of avatars')
    need(size_of('Avatar 1', home) == before, 'the sliders changed when the file was replaced', 'the sliders stayed the same')
    need(shows_test_head(picture('8-new-file')), 'the avatar is not visible after its file was replaced', 'the new file is visible')
    return "file replaced, sliders kept (without Android's file picker)"


def test9():
    """Checks the version, the name YipSnap and the golden star icon, as the phone shows them."""
    import numpy as np
    doing('checking the version')
    wanted = re.search(r'versionCode = (\d+); versionName = "([^"]+)"', open('android/app/build.gradle.kts').read())
    info = shell(f'dumpsys package {APP}')
    found = re.search(r'versionCode=(\d+)', info)[1], re.search(r'versionName=(\S+)', info)[1]
    need(found == wanted.groups(), f'the phone shows version {found}, expected {wanted.groups()}', f'version {found[1]}')
    asked = shell(f'dumpsys package {APP}').split('requested permissions:')[1].split('install permissions:')[0]
    need('CAMERA' in asked and 'INTERNET' not in asked and 'NETWORK_STATE' not in asked, f'the app asks for more than it should: {asked.split()}', 'no internet permission')
    doing("opening the page about the app in the phone's settings")
    shell(f'am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:{APP}')
    nodes = wait_for('YipSnap')
    p = picture('9-name-and-icon')
    x1, y1, x2, y2 = look('YipSnap', nodes)['box']
    middle = (x1 + x2) // 2  # the icon is right above the name
    r, g, b = np.moveaxis(np.asarray(p.crop((middle - 80, y1 - 180, middle + 80, y1 - 10))).astype(int), 2, 0)
    gold = ((r > 200) & (g > 130) & (b < 120)).mean() * 100
    say(f'Icon: {gold:.0f} % of it is gold')
    need(gold > 4, 'the icon is not the golden star', 'the golden star icon')
    return f'YipSnap {found[1]}, golden star'


def camera_starts():
    """How often the app has started or stopped the camera so far."""
    time.sleep(3)
    return int(re.findall(r'starts (\d+)', log('AVATAR'))[-1])


def test10():
    """Switches to Picture without the camera starting again, takes a picture with the timer and opens it in the gallery. Checks that it is saved, upright, shows the avatar and carries no hidden notes. Then looks at File and goes back to Video."""
    from check_video import shows_test_head
    before = saved('.jpg')
    start(demo=True, wait=3)
    home = ready()
    doing('switching to Picture')
    starts = camera_starts()
    tap('Picture', home)
    nodes = wait_for('Take a picture', 'Timer: 3 seconds')
    need(camera_starts() == starts, 'the camera started again when switching to Picture', 'the camera kept running when switching to Picture')
    time.sleep(2); picture('10a-picture-mode')
    doing('taking a picture')
    tap('Take a picture', nodes, pause=1); picture('10b-countdown')
    p = saved_picture(before)
    keep(p, '10c-the-picture')
    need(shows_test_head(p), 'the avatar is missing in the picture', 'the avatar is in the picture')
    line = log('AVATAR'); how = line[line.index(' last ') + 6:]
    say(f'The app says: {how}')
    need(how.endswith('large'), 'the picture came from the live view and not from a large picture of the camera', 'it is a large picture of the camera')
    doing('opening the picture in the gallery')
    tap('Your gallery', wait_for('Your gallery', 'Take a picture')); time.sleep(2); picture('10d-gallery')
    listed = re.search(r'(\d+) pictures', log('VIDEOS'))
    need(listed and int(listed[1]) == len(saved('.jpg')), f'{len(saved(".jpg"))} pictures are on the phone, but the app lists {listed and listed[1]}', 'every picture on the phone is in the gallery')
    shell('input tap 180 580')  # the first item, which is the new picture
    nodes = wait_for('Your picture', 'Share', 'Delete')
    need(shows_test_head(picture('10e-opened')), 'the gallery does not show the picture', 'the gallery shows the picture')
    tap('Close', nodes)
    doing('switching to File and back to Video')
    nodes = before_file = wait_for('File', 'Take a picture', 'Timer*'); starts = camera_starts()
    tap('File', nodes)
    nodes = wait_for('Open a file', 'Fit')
    picture('10f-file-mode')
    places = lambda n: [look(k, n)['box'] for k in ('Fit', 'Face', 'Light', 'Timer*', 'Settings', 'Switch camera', 'Camera tools')]
    need(places(nodes) == places(before_file), 'the icons moved when switching to File', 'every icon stays in its place in File')
    need(look('Timer*', nodes)['enabled'] == 'true', 'the timer cannot be used in File')
    need(look('Switch camera', nodes)['enabled'] == look('Camera tools', nodes)['enabled'] == 'false', 'the camera buttons can still be tapped in File', 'only the two camera buttons are switched off')
    tap('Video', nodes)
    wait_for('Record', 'Timer*', 'Switch camera')
    need(camera_starts() == starts, 'the camera started again when switching to File or Video', 'the camera kept running through File and Video')
    return f'{p.width} x {p.height}, avatar visible, in the gallery'


def test11():
    """Opens a sideways-stored photo of a real face and puts the avatar on it. Checks that the preview closes after saving and that the result is upright, shows the avatar on the face and does not keep the place where the photo was taken. Android's own window for choosing a file is not part of this."""
    from check_video import shows_test_head
    import numpy as np
    doing('making the test photo and opening it in the app')
    before = saved('.jpg')
    subprocess.run([sys.executable, 'tools/make_test_photo.py', '/tmp/photo.jpg'], check=True, timeout=120)
    adb('push', '/tmp/photo.jpg', f'{FILES}/photo.jpg')
    start(auto=True, photo=True)
    end = time.time() + 60
    while ' last photo' not in (line := log('AVATAR')):
        need(time.time() < end, f'the photo was not opened. {line[-300:]}')
        time.sleep(1)
    need('failed' not in line, 'the photo could not be used: ' + line[line.index(' last ') + 6:][:300])
    r, g, b = np.asarray(picture('11a-opened').resize((90, 200)))[20:160].reshape(-1, 3).mean(0)
    need(r > g, f'the preview shows the green test camera instead of the photo ({r:.0f} red, {g:.0f} green)', 'the preview shows the photo')
    doing('waiting until the app has saved the photo with the avatar')
    p = saved_picture(before)
    keep(p, '11b-the-result')
    closed(); picture('11c-after-saving')
    need(shows_test_head(p), 'the avatar is not on the face', 'the avatar is on the face')
    r, g, b = np.asarray(p.resize((180, 320)))[10, 20].astype(int)
    need(r > 180 and g < 80 and b < 80, 'the photo was turned the wrong way', 'the photo is the right way up')
    return f"{p.width} x {p.height}, upright, avatar on the face (without Android's own file window)"


def test12():
    """Makes three videos and a picture, opens the gallery and tries the filter. Then selects two videos with Multi-select, shares them, and deletes them. Checks that only these two are gone. It does not send anything to another app."""
    doing('making three videos and a picture')
    start(demo=True, wait=0, rounds=3)
    end = time.time() + 120
    while 'done, 3 saved' not in log('ROUNDS'):
        need(time.time() < end, f'the three recordings were not finished after 2 minutes. {log("AVATAR")[-300:]}')
        time.sleep(3)
    pictures_before = saved('.jpg')
    tap('Picture', ready())
    tap('Take a picture', wait_for('Take a picture'))
    saved_picture(pictures_before)
    clips, photos = videos(), saved('.jpg')

    doing('trying the filter')
    tap('Your gallery', wait_for('Your gallery', 'Take a picture'))
    nodes = wait_for('Multi-select', 'All', 'Videos', 'Pictures')
    need(not look('Share', nodes), 'Share shows although Multi-select is off')
    picture('12a-all')
    tap('Pictures', nodes); picture('12b-pictures')
    tap('Videos', nodes); picture('12c-videos')

    doing('selecting two videos')
    a, b, c, d = look('Videos', nodes)['box']
    row = d + 200  # inside the first row, just below the filter
    tap('Multi-select', nodes)
    nodes = wait_for('Tap to select', 'Select all', 'Delete', 'Share')
    need(look('Delete', nodes)['enabled'] == 'false', 'Delete can be tapped although nothing is selected')
    for x in (198, 540):
        shell(f'input tap {x} {row}'); time.sleep(1)
    nodes = wait_for('2 selected'); picture('12d-two-selected')
    tap('Select all', nodes)
    nodes = wait_for(f'{len(clips)} selected', 'Unselect all'); picture('12e-all-selected')
    say(f'  ✓ Select all takes the {len(clips)} videos and no picture')
    tap('Unselect all', nodes); wait_for('Tap to select')
    for x in (198, 540):
        shell(f'input tap {x} {row}'); time.sleep(1)
    nodes = wait_for('2 selected')

    doing('sharing the two videos')
    tap('Share', nodes, pause=4)
    there = shell('dumpsys activity activities')
    need('CHOOSER' in there or 'hooserActivity' in there, "Android's window for sharing did not open", "Android's window for sharing opens")
    picture('12f-sharing')
    shell('input keyevent 4'); time.sleep(2)

    doing('deleting the two videos')
    nodes = wait_for('2 selected')
    tap('Delete', nodes)
    nodes = wait_for('Delete 2 items?', '2 videos are removed*'); picture('12g-question')
    button = next((t for t in ('Delete 2', 'DELETE 2') if look(t, nodes)), None)
    need(button, 'the question has no button "Delete 2"')
    tap(button, nodes, pause=4)
    picture('12h-after')
    need(len(videos()) == len(clips) - 2, f'{len(clips) - len(videos())} videos were deleted instead of 2', 'two videos are gone')
    newest = sorted(clips, key=lambda f: f[-19:])[-2:]  # by the date and time in the name
    need(sorted(clips) == sorted(videos() + newest), 'the wrong videos were deleted', 'they are the two newest, which were selected')
    need(saved('.jpg') == photos, 'a picture was deleted too', 'the pictures are still there')
    listed = re.search(r'(\d+) in the list', log('VIDEOS'))
    need(listed and int(listed[1]) == len(clips) - 2, 'the gallery still lists the deleted videos', 'the gallery no longer lists them')
    need(not look('Share', wait_for('Multi-select')), 'Multi-select is still on after deleting', 'Multi-select is off again')

    doing('holding an item, and going back')
    shell(f'input swipe 198 {row} 198 {row} 1200'); time.sleep(1)
    wait_for('1 selected'); shell('input keyevent 4'); time.sleep(1)
    need(not look('1 selected', wait_for('Multi-select')), 'the back key did not turn Multi-select off', 'holding turns it on, the back key turns it off')
    return 'filter, Select all, sharing window, two of the videos deleted'


def test13():
    """Holds the picture to lock the focus, slides the sun up, and takes all colour out with a slider of the camera panel. Checks that the numbers follow and that the live picture and a taken picture are grey. The emulated camera cannot show whether focusing really makes anything sharper."""
    import numpy as np
    def colour(p):
        a = np.asarray(p.convert('RGB').resize((90, 90)), float)
        return float((a.max(2) - a.min(2)).mean())
    middle = (150, 250, 930, 1000)  # the picture, without the buttons
    number = lambda name, nodes: float(look(f'{name}, exact number', nodes)['text'])
    def ring(p):
        """How much of the white focus ring around (400, 700) is there, from 0 to 1."""
        a = np.asarray(p, int); t = np.linspace(0, 2 * np.pi, 120, endpoint=False)
        return max(float((a[(700 + r * np.sin(t)).astype(int), (400 + r * np.cos(t)).astype(int)].min(1) > 225).mean()) for r in range(106, 115))
    before = saved('.jpg')
    start(demo=True, wait=0)
    home = ready()
    p = picture('13a-before'); live = colour(p.crop(middle)); none = ring(p)
    doing('tapping the picture to focus')
    began = time.time(); shell('input tap 400 700')
    seen = []
    while time.time() < began + 4.5:
        p = picture('13b-focus'); seen.append((round(time.time() - began, 1), round(ring(p), 2)))
        if seen[-1][1] > .7:
            break
    say(f'Focus ring: {none:.2f} before the tap, then (seconds, how much of it) {seen}. {(re.search(r"exposure .*? aimed .*? video", log("AVATAR")) or [""])[0][:-6]}')
    need(seen[-1][1] > .7 and seen[-1][1] - none > .3, 'the focus ring does not appear after a tap', 'the focus ring appears')
    doing('holding the picture to lock focus and exposure')
    time.sleep(8)
    need(ring(picture('13b-later')) < .3, 'the focus ring does not fade', 'the focus ring fades by itself')
    shell('input swipe 400 700 400 700 1200'); time.sleep(2)
    wait_for('Focus and exposure locked')
    say('  ✓ holding the picture locks')
    doing('sliding the sun up')
    shell('input swipe 610 700 610 600 1500'); time.sleep(2); picture('13c-locked')
    how = re.search(r'exposure .*? aimed .*? video', log('AVATAR'))
    say(f'The app says: {how and how[0][:-6]}')
    doing('opening the camera tools')
    tap('Camera tools', home)
    nodes = wait_for('Exposure', 'Contrast', 'Saturation, exact number', 'White balance', 'Close')
    need(abs(number('Exposure', nodes) - 1) <= .1, f'the sun was moved to 1, but the exposure is {number("Exposure", nodes):g}', 'the Exposure slider follows the sun')
    doing('taking all colour out')
    tap('Saturation, exact number', nodes); shell('input text 0'); time.sleep(1); shell('input keyevent 66'); time.sleep(3)
    grey = colour(picture('13d-look').crop(middle))
    say(f'Colour in the live picture: {live:.1f} before, {grey:.1f} now')
    need(live > 6 and grey < 3, 'the Saturation slider does not change the picture', 'the live picture is grey')
    doing('releasing the lock')
    tap('Focus', nodes)
    nodes = wait_for('Lock focus and exposure, on', 'Close'); picture('13e-focus-panel')
    tap('Lock focus and exposure, on', nodes)
    tap('Close', wait_for('Lock focus and exposure, off', 'Close'))
    say('  ✓ the lock can be released')
    doing('taking a grey picture')
    tap('Picture', home)
    tap('Take a picture', wait_for('Take a picture'))
    p = saved_picture(before); keep(p, '13f-grey-picture')
    need(colour(p) < 3, 'the taken picture is not grey', 'the taken picture is grey too')
    doing('going back to normal')
    tap('Camera tools', wait_for('Camera tools', 'Take a picture'))
    nodes = wait_for('Look', 'Close')
    tap('Look', nodes)
    tap('Reset look', wait_for('Reset look'))
    nodes = wait_for('Saturation, exact number', 'Close')
    need(number('Saturation', nodes) == 100 and number('Exposure', nodes) == 0, 'the sliders did not go back to normal', 'the sliders are back to normal')
    tap('Close', nodes)
    tap('File', home)
    need(look('Camera tools', wait_for('Open a file', 'Camera tools'))['enabled'] == 'false', 'the camera tools can still be opened in File', 'the camera tools are switched off in File')
    return 'lock, sun and sliders work, in the live picture and in a taken one'


def settings_from_022(old):
    """Puts the saved settings of the avatar in use back to how version 0.22 left them."""
    shell(f'am force-stop {APP}')
    adb('root'); adb('wait-for-device')
    place = f'/data/data/{APP}/shared_prefs/app.xml'
    text = shell(f'cat {place}')
    found = re.search(r'<string name="active">([^<]+)</string>', text)
    need(found, 'the saved settings do not name an avatar')
    text = re.sub(r'\s*<(float|boolean) name="(room-light|[^"]*-(room|dynamic|match))"[^>]*/>', '', text)
    text = text.replace('</map>', ''.join(f'<float name="s-{found[1]}-{k}" value="{v}" />\n' for k, v in old.items()) + '</map>')
    with open('/tmp/settings.xml', 'w') as f:
        f.write(text)
    adb('push', '/tmp/settings.xml', '/data/local/tmp/settings.xml')
    shell(f'cat /data/local/tmp/settings.xml > {place}')  # keeps the owner of the file
    adb('unroot'); time.sleep(2); adb('wait-for-device')


def test14():
    """Puts the avatar on a photo with a pink lamp on the left and a blue one on the right, with each of the three kinds of room light. Checks that the buttons work, that Off shows other colours than Simple, and that with Dynamic the avatar turns pink on the left and blue on the right. Then puts back settings of 0.22 and checks what they become."""
    import numpy as np
    subprocess.run([sys.executable, 'tools/make_test_photo.py', '/tmp/lamps.jpg', 'lamps'], check=True, timeout=120)
    adb('push', '/tmp/lamps.jpg', f'{FILES}/photo.jpg')
    heads = []

    def colours(name):
        """Red minus blue on the left and on the right of the avatar's head."""
        before = saved('.jpg')
        start(auto=True, photo=True)
        p = saved_picture(before)
        keep(p, name)
        k = p.width / 1800
        side = lambda x: np.asarray(p.crop([int(v * k) for v in (x, 1000, x + 140, 1250)]), float).mean((0, 1))
        l, r = side(620), side(940)
        say(f'Left {l.round()}, right {r.round()}')
        heads.append(p.crop([int(v * k) for v in (400, 600, 1300, 1700)]).resize((450, 550)))
        return (l[0] - l[2]) - (r[0] - r[2])
    doing('saving the photo with Simple')
    simple = colours('14a-simple')
    doing('choosing Dynamic')
    start(demo=True)
    home = ready()
    tap('Light', home)
    nodes = wait_for('One colour and brightness for the whole head', 'Strength', 'Close')
    tap('Room light: Dynamic', nodes)
    nodes = wait_for('Each side takes on the light it gets', 'Close')
    picture('14b-dynamic')
    tap('Close', nodes)
    doing('saving the same photo with Dynamic')
    dynamic = colours('14c-dynamic')
    doing('choosing Off')
    start(demo=True)
    home = ready()
    tap('Light', home)
    nodes = wait_for('Room light: Off', 'Close')
    tap('Room light: Off', nodes)
    nodes = wait_for("The avatar's own colours", 'Colour', 'Close')
    picture('14d-off')
    tap('Colour', nodes)
    nodes = wait_for('Brightness', 'Warmth', 'Colour strength', 'Close')
    picture('14e-colour')
    tap('Close', nodes)
    doing('saving the same photo with Off')
    colours('14f-off')
    apart = float(np.abs(np.asarray(heads[2], float) - np.asarray(heads[0], float)).mean())
    say(f'Difference between left and right: {simple:.0f} with Simple, {dynamic:.0f} with Dynamic. Off and Simple are {apart:.1f} apart')
    from PIL import Image
    row = Image.new('RGB', (1350, 550))
    for n, h in enumerate((heads[2], heads[0], heads[1])): row.paste(h, (450 * n, 0))
    keep(row, '14g-off-simple-dynamic')
    need(dynamic > simple + 40, f'the avatar hardly took on the light of the lamps ({simple:.0f} with Simple, {dynamic:.0f} with Dynamic)', 'with Dynamic the avatar is pink on the left and blue on the right')
    need(apart > 4, f'Off looks the same as Simple ({apart:.1f} apart)', 'Off shows other colours than Simple')
    for old, says in (({'dynamic': '1.0', 'match': '60.0'}, 'Each side takes on the light it gets'), ({'match': '0.0'}, "The avatar's own colours")):
        doing(f'updating from 0.22 with {" and ".join(f"{k} {v}" for k, v in old.items())}')
        settings_from_022(old)
        start(demo=True)
        home = ready()
        tap('Light', home)
        nodes = wait_for(says, 'Strength', 'Close')
        want = '60' if 'dynamic' in old else '90'  # Match room at 0 is now Off, so Strength starts at its normal place again
        need(look(want, nodes), f'Strength is not {want} after the update', f'the old settings became "{says}", Strength {want}')
    picture('14h-after-the-update')
    tap('Room light: Simple', nodes)
    wait_for('One colour and brightness for the whole head')
    return f'colour difference between the sides: {simple:.0f} with Simple, {dynamic:.0f} with Dynamic; Off and Simple {apart:.1f} apart'


def test15():
    """Runs the heat test with short parts. Checks that every part gives numbers, that its test recording is deleted again, and that the normal picture with the avatar is back afterwards. The emulated phone has no real battery and says nothing about heat."""
    from check_video import shows_test_head
    everything = lambda: adb('logcat', '-d', '-s', 'HEAT').splitlines()
    before = videos()
    doing('running the heat test with 8 seconds per part')
    start(demo=True, hd=False, heat=8)
    end = time.time() + 300; shot = 0
    while not any('Heat test finished' in l or 'Heat test stopped' in l for l in everything()):
        need(time.time() < end, f'the heat test did not end. {" / ".join(everything()[-2:])[-500:]}')
        if not shot and any('HEAT' in l and ' 1 normal' in l for l in everything()):
            shot = 1; picture('15a-running')
        time.sleep(2)
    lines = [l.split('HEAT', 1)[1].split(': ', 1)[1] for l in everything() if ' I HEAT' in l and ': ' in l.split('HEAT', 1)[1]]
    for l in lines:
        say('  ' + l)
    need('Heat test finished' in lines[-1], f'the heat test did not run to its end: {lines[-1]}')
    parts = [l for l in lines if re.match(r'\d+ .*processor \d+ %', l)]
    need([int(l.split()[0]) for l in parts] == list(range(1, 14)), f'only {len(parts)} of 13 parts gave numbers', 'all 13 parts gave numbers')
    need(not any('not possible' in l for l in parts), 'a way of tracking did not work', 'tracking works on one and on two threads')
    doing('checking that everything is back to normal')
    time.sleep(12)
    need(videos() == before, 'the test recording was not deleted', 'the test recording is deleted')
    need(shows_test_head(picture('15b-afterwards')), 'the avatar is not back after the heat test', 'the avatar is back')
    now_shown = re.search(r'(\d+) shown', log('AVATAR'))
    need(now_shown and int(now_shown[1]) > 0, 'the live picture stands still after the heat test', 'the live picture runs')
    home = wait_for('Settings', 'Your gallery')
    tap('Settings', home); tap('More', wait_for('More', 'Close')); wait_for('Heat test', 'Copy results'); picture('15c-where-it-is')
    doing('checking that Copy results lists the lenses')
    tap('Copy results', wait_for('Copy results'), pause=4)
    say('  ' + log('LENSES'))
    need(re.search(r'Lenses: \d+ .*(front|back) .*zoom', log('LENSES')), 'Copy results did not list the lenses', 'the lenses are listed')
    pieces = '\n'.join(adb('logcat', '-d', '-s', 'PIECES').splitlines())
    say(pieces)
    need('Pieces: 1' in pieces and re.search(r'1 ball .*1536 triangles', pieces) and '64 × 64' in pieces and 'jawOpen 5.0 (1)' in pieces, 'Copy results did not list the pieces and shapes of the avatar', 'pieces and shapes are listed')
    return 'all 13 parts measured, test recording deleted, normal picture back'


def test16():
    """Opens a photo with the first avatar, changes to the second one in the preview and makes it bigger. Checks that the app asks after saving, that "Only this picture" keeps the old size and "Keep" the new one, and that going back without saving drops the change."""
    from check_video import shows_test_head
    subprocess.run([sys.executable, 'tools/make_test_photo.py', '/tmp/photo.jpg'], check=True, timeout=120)
    adb('push', '/tmp/photo.jpg', f'{FILES}/photo.jpg')
    doing('making sure that there are two avatars')
    start(demo=True)
    home = ready()
    if len(heads()) < 2:
        start(demo=True, twin=True)
        home = ready('Avatar: Second. Change')
    use('Second', home); old = size_of('Second', home)
    use('Avatar 1', home); first = size_of('Avatar 1', home)
    new = 150 if old != 150 else 145

    def opened(avatar):
        """Opens the photo and waits for its preview, with this avatar in use."""
        doing('opening the photo')
        start(photo=True)  # without the test helper that saves by itself
        nodes = wait_for('Save picture', 'Back to camera', f'Avatar: {avatar}. Change', 'Fit', seconds=60)
        need(not look('Record', nodes), 'the camera buttons show in the preview')
        return nodes

    def bigger(nodes):
        """Changes the size, only for this file."""
        tap('Fit', nodes)
        panel = wait_for('Only for this picture', 'Size, exact number', 'Close')
        need(size(panel) == old, f'the preview should start with size {old:g}, but it shows {size(panel):g}')
        type_size(new, panel); shell('input keyevent 66'); time.sleep(2)
        need(size(wait_for('Size, exact number')) == new, 'the typed size does not count')
        tap('Close', panel)

    nodes = opened('Avatar 1'); picture('16a-preview')
    doing('changing the avatar in the preview')
    tap('Avatar: *', nodes)
    panel = wait_for('Avatars', 'Second', 'Close'); picture('16b-avatars')
    need(not look('None', panel), '"None" can be chosen although a file is open')
    tap('Second', panel, pause=4); tap('Close', panel)
    nodes = wait_for('Avatar: Second. Change', 'Save picture')
    say('  ✓ the avatar changed and the photo stayed open')
    bigger(nodes); picture('16c-bigger')
    doing('saving, and keeping the change only for this picture')
    before = saved('.jpg')
    tap('Save picture', nodes)
    p = saved_picture(before); keep(p, '16d-the-result')
    need(shows_test_head(p), 'the avatar is missing in the saved picture', 'the avatar is in the saved picture')
    nodes = wait_for('Picture saved', 'Keep for Second', 'Only this picture', seconds=40); picture('16e-question')
    need(any(n['text'].endswith('You changed Size.') for n in nodes), 'the question does not say what was changed', 'the app asks and says what was changed')
    tap('Only this picture', nodes)
    home = closed()
    need(size_of('Second', home) == old, 'the size was kept although it was only for this picture', 'the saved size did not change')
    doing('going back without saving')
    bigger(nodes := opened('Second'))
    tap('Back to camera', nodes)
    home = closed()
    need(size_of('Second', home) == old, 'the size was kept although nothing was saved', 'without saving, the change is dropped')
    doing('saving again, and keeping the change for the avatar')
    bigger(nodes := opened('Second'))
    before = saved('.jpg')
    tap('Save picture', nodes); saved_picture(before)
    tap('Keep for Second', wait_for('Keep for Second', seconds=40))
    home = closed()
    need(size_of('Second', home) == new, 'the size was not kept for the avatar', 'the new size is kept for the avatar')
    use('Avatar 1', home)
    need(size_of('Avatar 1', home) == first, 'the other avatar changed too', 'the other avatar did not change')
    return 'avatar changed in the preview, adjustments kept only when wanted'


def test17():
    """Opens every tab of every panel and checks that the panel never changes its size. Then scrolls the longest list with a finger that starts on a slider. Checks that the last slider comes into view, that no slider moves and that the panel stays open."""
    start(demo=True, wait=3)
    home = ready()
    parts = {'Fit': ('Position', 'Eyes', 'Mouth', 'Ears'), 'Face': ('Brows', 'Eyes', 'Mouth', 'Moods'), 'Light': ('Room', 'Colour', 'Shading', 'Edges'),
             'Style': ('Looks', 'Accessories', 'Skins', 'Shape'), 'Settings': ('Video', 'Tracking', 'Live', 'More'), 'Camera tools': ('Look', 'Focus'), 'Avatar: *': ('Avatars',)}
    tops = {}
    for button, names in parts.items():
        doing(f'opening every tab of {button.strip(": *")}')
        tap(button, home)
        nodes = wait_for(names[0], 'Close')
        for name in names:
            if name != 'Avatars':
                tap(name, nodes, pause=.7)
                nodes = wait_for(name, 'Close')
            tops[f'{button.strip(": *")}, {name}'] = look('Close', nodes)['box'][1]  # the panel stands on a fixed line, so its top tells its height
        if button in ('Settings', 'Camera tools', 'Avatar: *'):
            picture(f'17-{button.strip(": *").lower().replace(" ", "-")}')
        tap('Close', nodes)
    say(f'Top of the panels: {tops}')
    need(len(set(tops.values())) == 1, f'the panels have different sizes: {tops}', f'all {len(tops)} tabs have the same size')

    def numbers(nodes):
        return {n['content-desc']: n['text'] for n in nodes if n['content-desc'].endswith(', exact number')}

    def swipe(name, nodes, way):
        """Moves the finger up (-1) or down (1), starting on this slider, away from its knob so that a wrong tap would show."""
        a, b, c, d = look(name, nodes, 'SeekBar')['box']
        x, y = a + (c - a) // 5, (b + d) // 2
        shell(f'input swipe {x} {y} {x + 8} {y + way * 260} 500'); time.sleep(2)

    doing('scrolling the list of Face, Mouth')
    tap('Face', home)
    tap('Mouth', wait_for('Mouth', 'Close'))
    first = wait_for('Mouth open', 'Close'); picture('17a-top-of-the-list')
    need(not look('Upper lip', first), 'the list is not longer than the panel, so scrolling cannot be tested')
    swipe('Frown', first, -1)
    end = screen(); picture('17b-end-of-the-list')
    need(look('Upper lip', end) and look('Close', end), 'the last slider did not come into view', 'the last slider comes into view')
    swipe('Frown', end, 1)
    back = screen()
    need(look('Mouth open', back) and look('Close', back), 'the list did not scroll back', 'the list scrolls back')
    swipe('Mouth open', back, 1)  # already at the top: this must not close the panel
    top = screen()
    need(look('Close', top), 'the panel closed while scrolling', 'the panel stays open at the top of the list')
    before, after = {**numbers(first), **numbers(end)}, {**numbers(end), **numbers(top)}
    need(len(before) == 5 and before == after, f'scrolling moved a slider: {before} before, {after} after', 'no slider moved')
    doing('swiping over a slider in a short list')
    tap('Eyes', top)
    first = wait_for('Blink', 'Close')
    swipe('Squint', first, -1); swipe('Blink', first, 1)
    after = screen()
    need(look('Close', after) and numbers(after) == numbers(first), f'swiping moved a slider: {numbers(first)} before, {numbers(after)} after', 'no slider moved in a short list either')
    return f'{len(tops)} tabs with one size, scrolling moves no slider'


def test18():
    """Taps the picture, pulls the zoom slider to 2x and checks that it snaps, that the camera follows and that the live picture really is a closer view of the same scene. Then the sign brings it back to 1x, and a video is recorded while the slider moves. Pinching with two fingers and the wide lens cannot be tested here: the test can only use one finger, and the emulated phone has no wide lens."""
    from check_video import check
    import numpy as np
    def small(p, box, k):
        q = p.crop(box).convert('L')
        return np.asarray(q.resize((max(1, round(q.width * k)), max(1, round(q.height * k)))), float)
    def alike(a, part, cx, cy):
        """The best match of a small picture in a larger one near one place, from 0 to 1. The emulated scene moves a little, so three dots either way are fine."""
        h, w = part.shape; t = part - part.mean(); best = 0.
        top, left = round(cy - h / 2), round(cx - w / 2)
        for y in range(max(0, top - 3), min(a.shape[0] - h, top + 3) + 1):
            for x in range(max(0, left - 3), min(a.shape[1] - w, left + 3) + 1):
                b = a[y:y + h, x:x + w]; b = b - b.mean(); best = max(best, float((b * t).sum() / (np.sqrt((b * b).sum() * (t * t).sum()) + 1e-6)))
        return best
    def zoom():
        m = re.search(r'zoom ([\d.]+) of ([\d.]+)', log('AVATAR')); need(m, 'the app does not say how far it zooms'); return float(m[1]), float(m[2])
    def bar():
        shell('input tap 400 700')
        nodes = wait_for('Zoom slider*'); return look('Zoom slider*', nodes)['box']
    def spot(box, mark):
        """The place of a mark on the slider, which has marks for 1, 2, 3 and 4."""
        d = (box[2] - box[0]) / 304
        return round(box[0] + 34 * d + (box[2] - box[0] - 68 * d) * (mark - 1) / 3), round(box[1] + 22 * d)
    start(demo=True, wait=0)
    home = ready()
    tap('Video', home)
    tap('Avatar: *', home)  # the test head always stays the same size, so it would only be in the way
    tap('None', wait_for('None', 'Close')); tap('Close', wait_for('Close')); time.sleep(2)
    before = picture('18a-1x')
    need(zoom() == (1, 1), f'the camera does not start at 1x: {zoom()}', 'the camera starts at 1x')
    doing('pulling the slider from 1x nearly to 2x')
    box = bar(); (x, y), (x2, _) = spot(box, 1), spot(box, 2)
    shell(f'input tap 400 700; input swipe {x} {y} {x2 + 12} {y} 1200'); time.sleep(1.5); picture('18b-slider')
    time.sleep(1); need(zoom()[1] == 2, f'the slider did not snap to 2x: {zoom()}', 'the slider snaps to 2x')
    need(abs(zoom()[0] - 2) < .02, f'the camera did not follow: {zoom()}', 'the camera follows')
    time.sleep(7); after = picture('18c-2x')
    whole = small(before, (0, 160, 1080, 1500), 1 / 20)
    # Zooming keeps the middle of the camera's picture (1030 down the screen) in place, so the rest has to land where that says.
    match = {k: round(alike(whole, small(after, (0, 300, 1080, 1300), 1 / 20 / k), 27, (1030 + (800 - 1030) / k - 160) / 20), 2) for k in (1.25, 1.5, 2, 2.5, 3)}
    say(f'Likeness to the picture before, if it were closer by this factor: {match}')
    need(match[2] > max(match.values()) - .03 and match[2] > match[1.5] + .04, f'the picture is not twice as close: {match}', 'the live picture is twice as close')
    doing('going back to 1x with the sign')
    tap('Zoom 2x, tap for 1x', wait_for('Zoom 2x, tap for 1x')); time.sleep(2)
    need(zoom() == (1, 1), f'the sign did not bring back 1x: {zoom()}', 'the sign brings back 1x')
    doing('recording while the slider moves')
    tap('Avatar: *', wait_for('Avatar: *')); tap('Avatar 1', wait_for('Avatar 1', 'Close')); tap('Close', wait_for('Close')); time.sleep(2)
    old = videos(); box = bar(); (x, y), (x3, _) = spot(box, 1), spot(box, 3)
    tap('Record', wait_for('Record')); time.sleep(4)
    shell(f'input tap 400 700; input swipe {x} {y} {(x + x3) // 2 + 30} {y} 2500'); time.sleep(1); picture('18d-recording')
    shell(f'input swipe {(x + x3) // 2 + 30} {y} {x3} {y} 2000'); time.sleep(2)
    need(zoom()[1] == 3, f'the slider does not work while recording: {zoom()}', 'the slider works while recording')
    tap('Stop', wait_for('Stop'))
    end = time.time() + 60
    while not (new := [v for v in videos() if v not in old]):
        need(time.time() < end, f'no video was saved. {log("AVATAR")[-300:]}'); time.sleep(2)
    time.sleep(4)
    frames = check(fetch(new[-1], '/tmp/zoom.mp4'), 4)
    keep(frames[len(frames) // 5], '18e-video-early'); keep(frames[-1], '18f-video-late')
    doing('switching the camera')
    tap('Switch camera', wait_for('Switch camera')); time.sleep(6)
    need(zoom()[1] == 1, f'the other camera does not start at 1x: {zoom()}', 'the other camera starts at 1x')
    tap('Switch camera', wait_for('Switch camera')); time.sleep(4)
    return f'slider, sign and recording work; likeness {match}'


def test19():
    """Records, pauses, changes the camera and the avatar's size, cancels one countdown, goes on, pauses once more and saves. Checks that the buttons change as they should, that the clock waits, that all of it is one video without the pauses, with sound that stays together with the picture, and that the app asks whether to keep the size."""
    from check_video import check, shows_test_head, times
    import numpy as np
    def shown(nodes):
        """The time on the clock, in seconds, and whether it says Paused."""
        for n in nodes:
            m = re.fullmatch(r'(Paused|●)\s+(\d+):(\d\d)( .*)?', n['text'])
            if m: return int(m[2]) * 60 + int(m[3]), m[1] == 'Paused'
        raise Wrong('the clock is not on the screen')
    start(demo=True, wait=0)
    home = ready()
    tap('Video', home)
    old = size_of('Avatar 1', home) if look('Avatar: Avatar 1. Change', home) else (use('Avatar 1', home), size_of('Avatar 1', home))[1]
    new = 150 if old != 150 else 145
    before = videos()
    doing('recording and pausing')
    tap('Record', wait_for('Record')); time.sleep(4)
    nodes = wait_for('Pause', 'Stop'); picture('19a-recording')
    need(not look('Record', nodes) and not look('Fit', nodes), 'other buttons show while recording', 'Pause and Stop take the place of the record button')
    tap('Pause', nodes); began = time.time()
    nodes = wait_for('Resume', 'Save', 'Switch camera', 'Camera tools', 'Avatar: *', 'Fit', 'Settings'); picture('19b-paused')
    need(not look('Your gallery', nodes) and not look('Picture', nodes) and not look('Stop', nodes), 'the gallery, the switch or Stop shows during a pause', 'Resume, Save and the tools show')
    held, still = shown(nodes); need(still and held >= 3, f'the clock does not say that the video is paused: {held} s')
    doing('changing things during the pause')
    tap('Switch camera', nodes, pause=5)
    tap('Fit', nodes); panel = wait_for('Only for this video', 'Size, exact number', 'Close')
    type_size(new, panel); shell('input keyevent 66'); time.sleep(2); tap('Close', panel)
    tap('Settings', nodes); panel = wait_for('Stays the same for the whole clip', 'Close'); picture('19c-settings')
    need(sum(n['text'] == 'Stays the same for the whole clip' for n in panel) == 2, 'quality and sound are not locked during the pause', 'quality and sound are locked'); tap('Close', panel)
    doing('cancelling the countdown')
    tap('Timer: off', nodes); nodes = wait_for('Timer: 3 seconds', 'Resume'); tap('Timer: 3 seconds', nodes); nodes = wait_for('Timer: 10 seconds', 'Resume')
    left, right = look('Resume', nodes)['box'], look('Save', nodes)['box']  # the cancel button lies in the middle of these two; reading the screen first could outlast the countdown
    tap('Resume', nodes, pause=.5); picture('19d-countdown'); shell(f'input tap {(left[0] + right[2]) // 2} {(left[1] + left[3]) // 2}'); say('Tapped the cancel button'); time.sleep(1.5)
    nodes = wait_for('Resume', 'Save', 'Timer: 10 seconds')
    need(shown(nodes) == (held, True), f'the clock did not wait: {held} s before, now {shown(nodes)}', 'the clock waited, and cancelling keeps the video paused')
    doing('going on')
    tap('Timer: 10 seconds', nodes); tap('Resume', wait_for('Timer: off', 'Resume')); away = time.time() - began
    time.sleep(4); nodes = wait_for('Pause', 'Stop'); picture('19e-going-on')
    more, still = shown(nodes); need(not still and held < more < held + 25, f'the clock went on wrongly: {held} s, then {more} s')
    tap('Pause', nodes); nodes = wait_for('Resume', 'Save'); total, _ = shown(nodes); time.sleep(4)
    doing('saving')
    tap('Save', nodes)
    nodes = wait_for('Video saved', 'Keep for Avatar 1', 'Only this video', seconds=40); picture('19f-question')
    need(any(n['text'].endswith('You changed Size.') for n in nodes), 'the question does not say what was changed', 'the app asks and says what was changed')
    tap('Only this video', nodes)
    home = wait_for('Record', 'Your gallery', 'Fit')
    need(size_of('Avatar 1', home) == old, 'the size was kept although it was only for this video', 'the saved size did not change')
    need(len(made := [v for v in videos() if v not in before]) == 1, f'there should be one new video, but there are {len(made)}', 'it is one video')
    doing('looking inside the video')
    path = fetch(made[0], '/tmp/paused.mp4'); frames = check(path, 6); pictures, sound = times(path, 'video'), times(path, 'audio')
    say(f'The clock said {total} s, the video lasts {pictures[-1]:.1f} s and its sound {sound[-1]:.1f} s; the first pause took {away:.0f} s')
    need(abs(pictures[-1] - total) < 2.5, 'the video is not as long as the clock said', 'the pauses are not in the video')
    need(abs(sound[-1] - pictures[-1]) < 1, 'sound and picture do not end together', 'sound and picture end together')
    gap = lambda t: max(b - a for a, b in zip(t, t[1:]))
    say(f'Longest wait between two pictures: {gap(pictures):.2f} s, between two pieces of sound: {gap(sound):.2f} s')
    # The emulated phone records 2 to 5 pictures a second, depending on the computer it gets. A hole is a wait that stands out from that pace.
    pace = (pictures[-1] - pictures[0]) / (len(pictures) - 1); most = max(1.2, 4.5 * pace); at = max(range(1, len(pictures)), key=lambda i: pictures[i] - pictures[i - 1])
    say(f'Usual wait between two pictures: {pace:.2f} s; the longest one starts {pictures[at - 1]:.1f} s into the video, up to {most:.2f} s is fine')
    need(gap(pictures) < most and gap(sound) < .3, 'there is a hole in the video', 'there is no hole in the video')
    n = len(frames); early, late = frames[n // 5], frames[-n // 6]
    keep(early, '19g-video-before'); keep(late, '19h-video-after')
    need(early.size == late.size and shows_test_head(early) and shows_test_head(late, dim=True), 'the avatar is missing in the video', 'the avatar is there before and after the pause')
    far = float(np.abs(np.asarray(early.convert('L'), float) - np.asarray(late.convert('L'), float)).mean()); say(f'Difference between before and after the pause: {far:.0f}')
    need(far > 12, 'the other camera is not in the video', 'the other camera is in the same video')
    tap('Switch camera', wait_for('Switch camera')); time.sleep(3)
    return f'one video of {pictures[-1]:.0f} s, without {away:.0f} s of pause'


def test20():
    """Gives the first avatar a head with pink glasses. Takes them off and on, adds a blue skin, saves a look and puts it on again. Then opens a photo, changes the style only for this picture, and checks that the saved picture shows it and the avatar keeps its own style."""
    import numpy as np
    def colours(p):
        """How much of the middle of the picture is orange, blue and pink, in percent."""
        a = np.asarray(p.convert('RGB')).astype(int); r, g, b = np.moveaxis(a[len(a) // 5:int(len(a) * .62)], 2, 0)
        c = [float(m.mean() * 100) for m in ((r > 170) & (r - g > 60) & (r - b > 90), (b > 130) & (b - r > 80) & (b - g > 40), (r > 130) & (b > 110) & (r - g > 90) & (b - g > 80))]
        say('Orange {:.1f} %, blue {:.1f} %, pink {:.1f} %'.format(*c)); return c
    def check(p, skin, glasses, photo=False):
        """The original head is orange, the skin blue, the glasses pink. The photo has an orange suit of its own."""
        o, b, g = colours(p)
        need((o > 3 and b < 1.5) if skin == 'orange' else (b > 3 and (photo or o < 1.5)), f'the head should be {skin}', f'the head is {skin}')
        need(g > 1.5 if glasses else g < .3, f'the glasses should be {"on" if glasses else "off"}', f'the glasses are {"on" if glasses else "off"}')
    def panel(tab, nodes, *more):
        """Opens this tab of Style."""
        tap('Style', nodes); p = wait_for('Looks', 'Skins', 'Close'); tap(tab, p, pause=2); return wait_for('Looks', 'Skins', 'Close', *more)
    subprocess.run([sys.executable, 'tools/make_test_head.py', '/tmp/style.glb', '/tmp/skin.png'], check=True, timeout=60)
    subprocess.run([sys.executable, 'tools/make_test_photo.py', '/tmp/photo.jpg'], check=True, timeout=120)
    start(demo=True, wait=0); use('Avatar 1', ready())
    adb('push', '/tmp/style.glb', f'{FILES}/head.glb'); adb('push', '/tmp/skin.png', f'{FILES}/skin.png'); adb('push', '/tmp/photo.jpg', f'{FILES}/photo.jpg')
    doing('giving the avatar a head with glasses')
    start(demo=True, swap=True); time.sleep(8); home = ready('Avatar: Avatar 1. Change')
    check(picture('20a-with-glasses'), 'orange', True)
    doing('taking the glasses off')
    nodes = panel('Accessories', home, 'Glasses, on', 'Choose pieces', '1 of 2', 'Saved for Avatar 1'); picture('20b-accessories')
    need(not look('ball, on', nodes), 'the head itself is offered as an accessory', 'only the glasses are offered')
    tap('Glasses, on', nodes, pause=2); nodes = wait_for('Glasses, off'); check(picture('20c-without-glasses'), 'orange', False)
    doing('choosing which pieces are offered')
    tap('Choose pieces', nodes); nodes = wait_for('Pieces of Avatar 1', 'Glasses, on', 'ball, off', 'Pieces not chosen stay as they are.'); picture('20d-pieces')
    tap('ball, off', nodes); nodes = wait_for('ball, on'); tap('Back to accessories', nodes); nodes = wait_for('2 of 2', 'ball, on', 'Glasses, off')
    tap('Choose pieces', nodes); tap('ball, on', wait_for('Pieces of Avatar 1')); wait_for('ball, off'); shell('input keyevent 4'); time.sleep(1.5); wait_for('1 of 2', 'Glasses, off')
    say('  ✓ the list of pieces decides what is offered, and Back leaves it')
    doing('adding a skin')
    start(demo=True, skin=True)
    nodes = wait_for('What is this texture for?', seconds=60); picture('20e-what-for')
    need((n := look('ball (Body)', nodes)) and n['checked'] == 'true' and look('Glasses (Frame)', nodes), 'the app does not suggest the head for this picture', 'the app suggests the right piece')
    tap('Use' if look('Use', nodes) else 'USE', nodes, pause=4)
    home = ready(); check(picture('20f-skin'), 'blue', False)
    doing('saving a look')
    nodes = panel('Looks', home, 'Save this', 'Hold a look to rename or remove it.'); tap('Save this', nodes, pause=4)
    nodes = wait_for('Sky body, in use'); time.sleep(3); picture('20g-look-saved')
    tap('Save this', nodes, pause=.5); wait_for('Sky body, in use'); need(len([n for n in screen() if n['content-desc'].startswith('Sky body')]) == 1, 'the same look was saved twice', 'the same look is not saved twice')
    doing('going back to the original skin, and then to the look')
    tap('Skins', nodes); nodes = wait_for('Original', 'Sky body, in use', 'Add'); time.sleep(2); picture('20h-skins')
    tap('Original', nodes, pause=3); nodes = wait_for('Original, in use', 'Sky body'); check(picture('20i-original'), 'orange', False)
    tap('Accessories', nodes); tap('Glasses, off', wait_for('Glasses, off'), pause=2); nodes = wait_for('Glasses, on'); check(picture('20j-glasses-on'), 'orange', True)
    tap('Looks', nodes); nodes = wait_for('Sky body'); need(not look('Sky body, in use', nodes), 'the look is marked although something else is on')
    tap('Sky body', nodes, pause=3); wait_for('Sky body, in use'); check(picture('20k-look-on'), 'blue', False)
    doing('changing the style only for one photo')
    start(photo=True); nodes = wait_for('Save picture', 'Back to camera', 'Style', seconds=60); check(picture('20l-photo'), 'blue', False, photo=True)
    nodes = panel('Accessories', nodes, 'Glasses, off', 'Only for this picture'); tap('Glasses, off', nodes, pause=2); nodes = wait_for('Glasses, on'); tap('Close', nodes)
    before = saved('.jpg'); tap('Save picture', wait_for('Save picture')); p = saved_picture(before); keep(p, '20m-the-result'); check(p, 'blue', True, photo=True)
    nodes = wait_for('Picture saved', 'Keep for Avatar 1', 'Only this picture', seconds=40)
    need(any(n['text'].endswith('You changed Style.') for n in nodes), 'the question does not say that the style was changed', 'the app asks whether to keep the style')
    tap('Only this picture', nodes); home = closed()
    doing('starting again')
    start(demo=True); home = ready('Avatar: Avatar 1. Change'); check(picture('20n-after-a-restart'), 'blue', False)
    tap('Avatar: *', home); wait_for('Avatars', 'Avatar 1, in use'); time.sleep(3); picture('20o-avatars')
    return 'glasses off and on, a skin and a look, also only for one photo'


def test21():
    """Gives the first avatar a head with shapes of its own. Moves one with the finger and by number and checks that the head changes, that only the right shapes are offered, that a look keeps them, and that a change for one photo stays with that photo."""
    import numpy as np
    from PIL import Image
    def height(p):
        """How high the top of the orange head reaches above a fixed line, in percent of the picture. The chin does not count, because the test face opens and closes its mouth."""
        a = np.asarray(p.convert('RGB')).astype(int)[:int(p.height * .62)]; r, g, b = np.moveaxis(a, 2, 0)
        rows = np.flatnonzero(((r > 170) & (r - g > 60) & (r - b > 90)).mean(1) > .04)
        need(len(rows), 'the orange head is not in the picture')
        h = float((len(a) - rows[0]) / p.height * 100); say(f'The head reaches {h:.1f} % up'); return h
    def shape(nodes, *more):
        tap('Style', nodes); p = wait_for('Looks', 'Shape', 'Close'); tap('Shape', p); return wait_for('Shape', 'Close', *more)
    def number(nodes, name='Ears 1'):
        return int(look(f'{name}, exact number', nodes)['text'])
    def enter(value, nodes):
        tap('Ears 1, exact number', nodes); shell(f'input text {value}'); time.sleep(1); shell('input keyevent 66'); time.sleep(2.5)
        nodes = wait_for('Ears 1, exact number', 'Close'); need(number(nodes) == value, f'{value} was typed, but it says {number(nodes)}', f'the typed {value} counts'); return nodes
    subprocess.run([sys.executable, 'tools/make_test_head.py', '/tmp/style.glb', '/tmp/skin.png'], check=True, timeout=60)
    subprocess.run([sys.executable, 'tools/make_test_photo.py', '/tmp/photo.jpg'], check=True, timeout=120)
    start(demo=True, wait=0); use('Avatar 1', ready())
    adb('push', '/tmp/style.glb', f'{FILES}/head.glb'); adb('push', '/tmp/photo.jpg', f'{FILES}/photo.jpg')
    doing('giving the avatar a head with shapes')
    start(demo=True, swap=True); time.sleep(8); home = ready('Avatar: Avatar 1. Change')
    tap('Style', home); nodes = wait_for('Looks', 'Skins', 'Close'); tap('Skins', nodes, pause=2); nodes = wait_for('Original*')
    if not look('Original, in use', nodes): tap('Original', nodes, pause=3)  # another test may have left the blue skin on
    doing('opening the Shape tab')
    tap('Shape', wait_for('Shape')); nodes = wait_for('Ears 1', 'Choose shapes', '1 of 2', 'Reset shape', 'Saved for Avatar 1')
    need(not look('Hearts', nodes), 'Hearts has a slider although it looks like an expression', 'only the ears are offered at first')
    low = height(picture('21a-shape-at-0'))
    doing('dragging the slider')
    a, b, c, d = look('Ears 1', nodes, 'SeekBar')['box']; y = (b + d) // 2; edge = 37
    drag = subprocess.Popen(['adb', 'shell', f'input swipe {a + edge} {y} {c - edge - 5} {y} 5000']); time.sleep(3); picture('21b-dragging'); drag.wait(60); time.sleep(1)
    nodes = wait_for('Ears 1, exact number', 'Close'); need(number(nodes) > 85, f'the slider was dragged to the end, but it says {number(nodes)}', 'the slider follows the finger')
    time.sleep(3); high = height(picture('21c-tall')); need(high > low + 3, f'the head did not get taller ({low:.1f} and {high:.1f} %)', 'the head gets taller')
    doing('typing a number, and resetting')
    nodes = enter(100, nodes); tap('Reset shape', nodes, pause=3); nodes = wait_for('Ears 1, exact number'); need(number(nodes) == 0, 'the slider is not back at 0', 'the slider is back at 0')
    back = height(picture('21d-reset')); need(abs(back - low) < 2.5, f'the head did not go back to its shape ({low:.1f} and {back:.1f} %)', 'the head is as before')
    doing('choosing shapes')
    tap('Choose shapes', nodes); nodes = wait_for('Shapes of Avatar 1', 'Ears 1, on', 'Hearts, off', 'Face tracking and speech shapes are left out.'); picture('21e-choose')
    wrong = [n for n in ('jawOpen', 'mouthSmileLeft', 'vrc.v aa', 'Angry', 'Still') if look(f'{n}, *', nodes)]
    need(not wrong, f'the list also offers {wrong}', 'face tracking, speech, moods and shapes that move nothing are left out')
    tap('Hearts, off', nodes); tap('Back to shape', wait_for('Hearts, on')); nodes = wait_for('Hearts', 'Ears 1, exact number', '2 of 2'); picture('21f-two-sliders')
    doing('saving a look')
    nodes = enter(100, nodes); tap('Looks', nodes); nodes = wait_for('Save this'); count = lambda nodes: len([n for n in nodes if n['content-desc'].startswith('Original')])
    old = count(nodes); tap('Save this', nodes, pause=4); nodes = wait_for('Original*'); time.sleep(3); picture('21g-look-saved')
    need(count(nodes) == old + 1, 'the look was not saved', 'the look is saved')
    name = next(n['content-desc'] for n in nodes if n['content-desc'].startswith('Original') and n['content-desc'].endswith(', in use'))[:-len(', in use')]
    tap('Shape', nodes); tap('Reset shape', wait_for('Reset shape'), pause=2); tap('Looks', wait_for('Looks')); nodes = wait_for(name); tap(name, nodes, pause=3); nodes = wait_for(f'{name}, in use')
    again = height(picture('21h-look-on')); need(again > low + 3, f'the look did not bring the shape back ({again:.1f} %)', 'the look brings the shape back')
    doing('changing the shape only for one photo')
    start(photo=True); nodes = wait_for('Save picture', 'Back to camera', 'Style', seconds=60); picture('21i-photo')
    nodes = shape(nodes, 'Ears 1, exact number', 'Only for this picture'); need(number(nodes) == 100, 'the photo does not start with the shape of the avatar', 'the photo starts with the shape of the avatar')
    nodes = enter(20, nodes); tap('Close', nodes); before = saved('.jpg'); tap('Save picture', wait_for('Save picture')); keep(saved_picture(before), '21j-the-result')
    nodes = wait_for('Picture saved', 'Only this picture', seconds=40); need(any(n['text'].endswith('You changed Style.') for n in nodes), 'the question does not say that the style was changed', 'the app asks whether to keep the style')
    tap('Only this picture', nodes); closed()
    doing('starting again')
    start(demo=True); home = ready('Avatar: Avatar 1. Change'); time.sleep(2); picture('21k-after-a-restart')
    nodes = shape(home, 'Ears 1, exact number', '2 of 2'); need(number(nodes) == 100, f'after a restart the shape is at {number(nodes)} instead of 100', 'the shape is still there after a restart')
    return f'head reaches {low:.0f} % up, {high:.0f} % with the shape; kept in a look, and changed for one photo only'


def test22():
    """Opens the panel for adding an avatar. Then lets the app make heads of whole made-up avatars: an FBX with its textures beside it, one without face tracking, which has to be refused, and a VRM. Looks whether only the head is left and whether it has its textures."""
    import numpy as np
    def bring(file):
        """Starts the app, which then takes this file as if the user had chosen it."""
        shell(f'rm -f {FILES}/Test_avatar.fbx {FILES}/Test_avatar.vrm'); adb('push', f'/tmp/avatars/{file}', f'{FILES}/Test_avatar{os.path.splitext(file)[1]}')
        start(**{'demo': True, 'wait': 0, 'import': True})
    def check(p):
        """The head is orange and cream, and the glasses are pink."""
        a = np.asarray(p.convert('RGB')).astype(int); r, g, b = np.moveaxis(a[len(a) // 5:int(len(a) * .62)], 2, 0)
        o, k = (float(m.mean() * 100) for m in ((r > 170) & (r - g > 60) & (r - b > 90), (r > 130) & (b > 110) & (r - g > 90) & (b - g > 80)))
        say(f'Orange {o:.1f} %, pink {k:.1f} %')
        need(o > 2, 'the head does not have its texture', 'the head has its texture'); need(k > .3, 'the glasses are missing or without their texture', 'the glasses have their texture')
    def no_body(p):
        """The body would be a wide piece below the head. Only looks at the plain page with the textures, because the room of the emulated camera is full of colours."""
        a = np.asarray(p.convert('RGB')).astype(int); h, w = a.shape[:2]; a = a[int(h * .11):int(h * .335)]; there = np.abs(a - a[2, 2]).max(2) > 40; rows = np.flatnonzero(there.any(1))
        need(len(rows) > h * .1, 'the page shows no preview'); wide = lambda y: int(there[y].sum()); low, middle = wide(rows[-1] - 3), max(map(wide, rows))
        say(f'The preview is {middle / w * 100:.0f} % of the screen wide, and {low / w * 100:.0f} % at its lower end'); need(low < middle * .7, 'the body is still there', 'the head ends in a round chin, without a body')
    def avatars(home):
        tap('Avatar: *', home); nodes = wait_for('Avatars', 'Add', 'Close'); return nodes, len([n for n in nodes if n['content-desc'].startswith('Test avatar')])
    from PIL import Image
    Image.open('/tmp/avatars/Test_Frame.png').convert('RGB').save('/tmp/avatars/Test_Frame.tga', compression='tga_rle')  # one texture as Targa, which Android itself cannot read
    for name in ('Test_Head.png', 'Test_Suit.png', 'Test_Frame.tga'):
        adb('push', f'/tmp/avatars/{name}', f'{FILES}/{name}')
    doing('opening the panel for adding an avatar')
    start(demo=True, wait=0); nodes, _ = avatars(ready())
    tap('Add', nodes); nodes = wait_for('Add an avatar', 'Choose file', 'It needs face tracking blendshapes, otherwise its face cannot move.'); picture('22a-add')
    tap('Back to avatars', nodes); wait_for('Avatars', 'Add')
    doing('adding an FBX file')
    bring('avatar.fbx'); nodes = wait_for('Textures for Test avatar', 'Head Mat, no texture yet', 'Frame, no texture yet', 'Choose all textures at once', 'Add without textures', seconds=90); time.sleep(4); picture('22b-textures')
    need(not look('Suit*', nodes), 'the suit is offered although it is not part of the head', 'only what belongs to the head is asked about')
    tap('Choose all textures at once', nodes, pause=4); nodes = wait_for('Head Mat, Test_Head.png', 'Frame, Test_Frame.tga', 'Add avatar'); time.sleep(3); no_body(picture('22c-textures-found')); say('  ✓ the textures found their parts by their names')
    tap('Add avatar', nodes, pause=4); nodes = wait_for('Test avatar was added', 'OK', seconds=60); picture('22d-added')
    need(look('Some face tracking blendshapes are missing. These will not move: *', nodes), 'the app does not say what will not move', 'the app says what will not move')
    tap('OK', nodes, pause=3); nodes = wait_for('Size, exact number', 'Close'); need(True, '', 'Fit is open for setting the size'); tap('Close', nodes); time.sleep(3); check(picture('22e-from-fbx'))
    doing('refusing an avatar without face tracking')
    bring('none.fbx'); nodes = wait_for("This avatar can't be used", 'It has no face tracking blendshapes, so its face cannot move. Nothing was added.', 'Other file', seconds=90); picture('22f-refused')
    tap('Close', nodes, pause=2); nodes, many = avatars(ready()); need(many == 1, f'there are {many} avatars called Test avatar instead of 1', 'nothing was added'); tap('Close', nodes)
    doing('adding a VRM file, which holds its textures')
    bring('avatar.vrm'); nodes = wait_for('Test avatar was added', 'OK', seconds=90); tap('OK', nodes, pause=3); nodes = wait_for('Size, exact number', 'Close'); tap('Close', nodes); time.sleep(3); check(picture('22g-from-vrm'))
    nodes, many = avatars(ready()); time.sleep(3); picture('22h-avatars'); need(many == 2, f'there are {many} avatars called Test avatar instead of 2', 'both avatars are in the list')
    shell(f'rm -f {FILES}/Test_*')
    return 'heads made from an FBX and a VRM, and an avatar without face tracking refused'


# ---------- running and reporting ----------
def crashes():
    """Crash reports of the app since this test began."""
    text = adb('logcat', '-b', 'crash', '-d', check=False)
    return text if re.search(rf'(Process: |>>> |name: ){re.escape(APP)}', text) else ''


def run(n):
    if (only := os.environ.get('ONLY', '').split()) and str(n) not in only:
        say(f'Left out: this trial run only makes the tests {", ".join(only)}')
        return 0
    os.makedirs(RESULTS, exist_ok=True)
    note = lambda result, text: json.dump({'result': result, 'text': text, 'seconds': round(time.time() - began)}, open(f'{RESULTS}/{n}.json', 'w'))
    began = time.time()
    note('did not finish', '')
    say(f'Test {n} of {len(NAMES)}: {NAMES[n]}\n{globals()[f"test{n}"].__doc__}')
    adb('logcat', '-b', 'all', '-c', check=False)
    wrong = text = ''
    try:
        if n > 1:  # every test can run by itself, even if test 1 did not get this far
            adb('push', '/tmp/head.glb', f'{FILES}/head.glb')
        text = globals()[f'test{n}']()
    except (Wrong, ValueError) as e:
        wrong = str(e)
    except Exception as e:  # a fault in the test itself also counts as failed
        import traceback; traceback.print_exc()
        wrong = f'the test itself broke: {type(e).__name__}: {e}'
    crash = crashes()
    if crash:
        wrong = 'the app crashed' + (f'; {wrong}' if wrong else '')
    wrong = ' '.join(wrong.split())
    note('failed' if wrong else 'passed', f'While {now[0]}: {wrong}' if wrong else text)
    if not wrong:
        say(f'\nPASSED: {text}')
        return 0
    say('\n::group::Technical details, for Claude')
    try:
        picture(f'{n}-when-it-failed')
        say('Readable on the screen:', ' | '.join(t for x in screen() if (t := x['content-desc'] or x['text']))[:1500])
    except Exception:
        pass
    say(crash[-6000:])
    say('\n'.join(l[-700:] for l in adb('logcat', '-d', '-s', 'AVATAR', 'VIDEOS', check=False).splitlines()[-8:]))
    say('::endgroup::')
    # The last lines of the step and the box at the top of the page say the same: what was tried and what went wrong.
    say(f'\nTEST {n} FAILED\n  What it was doing: {now[0]}\n  What went wrong:   {wrong}\n  Picture:           {n}-when-it-failed.jpg in "test-pictures", at the bottom of the run page\n')
    say(f'::error title=Test {n} failed - {NAMES[n]}::While {now[0]}: {wrong}')
    return 1


def results():
    version = re.search(r'versionName = "([^"]+)"', open('android/app/build.gradle.kts').read())[1]
    rows, good = [], 0
    for n, name in NAMES.items():
        try:
            r = json.load(open(f'{RESULTS}/{n}.json'))
        except OSError:
            r = {'result': 'not run', 'text': '', 'seconds': 0}
        good += r['result'] == 'passed'
        cell = r['text'].replace('|', '/').replace('<', '&lt;')
        rows.append(f"| {n} | {name} | {'✅' if r['result'] == 'passed' else '❌'} {r['result']} | {cell} | {r['seconds'] // 60}:{r['seconds'] % 60:02} |")
    text = '\n'.join([f'## YipSnap {version}: {good} of {len(NAMES)} tests passed', '', '| | Test | Result | Details | Time |', '|---|---|---|---|---|', *rows, '',
                      'An emulated phone cannot show how smooth the app runs on a real one. The pictures taken during the tests are in "test-pictures" further down this page.', ''])
    say(text)
    if path := os.environ.get('GITHUB_STEP_SUMMARY'):
        open(path, 'a').write(text)


def pictures():
    """All test pictures as one, ten in a row, in the order of their names."""
    from PIL import Image
    files = sorted(glob.glob(f'{OUT}/*.jpg'))
    sheet = Image.new('RGB', (2250, 500 * max(1, -(-len(files) // 10))))
    for i, f in enumerate(files):
        p = Image.open(f); p.thumbnail((225, 500)); sheet.paste(p, (i % 10 * 225, i // 10 * 500))
    say('In this order, ten in a row:', ', '.join(os.path.basename(f)[:-4] for f in files))
    b = io.BytesIO(); sheet.save(b, 'JPEG', quality=60)
    t = base64.b64encode(b.getvalue()).decode()
    for k in range(0, len(t), 20000):
        say('SHOT all', t[k:k + 20000])


if __name__ == '__main__':
    what = sys.argv[1]
    sys.exit(results() if what == 'results' else pictures() if what == 'pictures' else run(int(what)))
