"""Writes a sideways-stored phone picture of a real face (a public NASA portrait) with a made-up place in its hidden notes, for testing. With "lamps" as a second word, pink light falls on it from the left and blue light from the right."""
import sys
import numpy as np
from PIL import Image, ImageDraw
from skimage import data
p = Image.new('RGB', (1800, 3200), (110, 120, 130))
p.paste(Image.fromarray(data.astronaut()).resize((2750, 2750)), (-350, 450))
if 'lamps' in sys.argv:
    t = np.clip((np.arange(1800) - 850) / 260, -1, 1)[None, :, None]
    light = (1 - t) / 2 * np.array([1.15, .4, .8]) + (1 + t) / 2 * np.array([.35, .55, 1.25])
    p = Image.fromarray((np.clip(np.asarray(p, np.float32) * light, 0, 255)).astype('uint8'))
ImageDraw.Draw(p).rectangle((50, 50, 350, 200), fill=(255, 0, 0))  # red box marks the top left
notes = Image.Exif()
notes[0x112] = 6  # "turn me clockwise"
notes[0x8825] = {1: 'N', 2: (10.0, 0.0, 0.0), 3: 'E', 4: (20.0, 0.0, 0.0)}  # a spot that stands for the place where a picture was taken
p.transpose(Image.Transpose.ROTATE_90).save(sys.argv[1], quality=92, exif=notes)
