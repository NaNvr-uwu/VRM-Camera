"""Looks inside a finished video: length, picture and sound. Raises ValueError in plain words if something is wrong."""
import av
import numpy as np


def times(path, kind):
    with av.open(path) as c:
        streams = [s for s in c.streams if s.type == kind]
        return sorted(float(p.pts * p.time_base) for p in c.demux(streams[0]) if p.pts is not None) if streams else []


def detail(picture):
    """How much fine detail a picture has; a blurred one has almost none."""
    return float(np.abs(np.diff(np.asarray(picture.convert('L'), float), axis=1)).mean())


def check(path, seconds):
    """Returns every picture of the video. The video must last at least the given number of seconds."""
    pictures, sound = times(path, 'video'), times(path, 'audio')
    if not pictures:
        raise ValueError('the video has no pictures')
    with av.open(path) as c:
        size = f'{c.streams.video[0].width} x {c.streams.video[0].height}'
        frames = [f.to_image() for f in c.decode(video=0)]
    print(f'Video: {size}, {len(pictures)} pictures, {pictures[-1]:.1f} s long. Sound: {len(sound)} pieces, ends at {sound[-1] if sound else 0:.1f} s.')
    if pictures[-1] < seconds:
        raise ValueError(f'the video is only {pictures[-1]:.1f} s long, expected at least {seconds} s')
    if len(sound) < 20 or sound[-1] < pictures[-1] * .7:
        raise ValueError('the video has no proper sound')
    for name, f in (('first', frames[0]), ('middle', frames[len(frames) // 2]), ('last', frames[-1])):
        g = np.asarray(f.convert('L'), float)
        print(f'The {name} picture: brightness {g.mean():.0f}, contrast {g.std():.0f}')
        if g.mean() < 12 or g.std() < 4:
            raise ValueError(f'the {name} picture of the video is black or empty')
    return frames


def shows_test_head(picture, dim=False):
    """The test head is an egg with orange and cream squares. Looks for both colours in the middle of the picture. In the darker room of the back camera (dim) the head takes on the room's light, so the colours are darker there."""
    a = np.asarray(picture.convert('RGB')).astype(int)
    r, g, b = np.moveaxis(a[len(a) // 4:int(len(a) * .62)], 2, 0)
    if dim:
        orange = ((r > 180) & (g > 60) & (g < 130) & (b < 90) & (r - g > 90)).mean() * 100
        cream = ((r > 200) & (g > 165) & (b > 120) & (r - b > 40) & (r - g < 60)).mean() * 100
    else:
        orange = ((r > 210) & (g > 90) & (g < 150) & (b < 100)).mean() * 100
        cream = ((r > 235) & (g > 220) & (b > 150) & (b < 215) & (r - b > 25)).mean() * 100
    print(f'Test head: {orange:.1f} % orange, {cream:.1f} % cream (at least 3 % each)')
    return orange >= 3 and cream >= 3
