"""Writes a short sideways-stored phone video of a real face (a public NASA portrait that sways) with an A-like hum in syllables, for testing."""
import subprocess, sys, imageio_ffmpeg, numpy as np
from PIL import Image, ImageDraw
from skimage import data
ff = imageio_ffmpeg.get_ffmpeg_exe(); W, H, N = 720, 1280, 180
face = Image.fromarray(data.astronaut()).resize((1100, 1100))
p = subprocess.Popen([ff, '-v', 'error', '-y', '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-s', f'{W}x{H}', '-r', '30', '-i', '-', '-f', 'lavfi', '-i', 'aevalsrc=exprs=(0.02+0.12*gt(sin(2*PI*3*t)\\,0))*(sin(2*PI*140*t)+sin(2*PI*700*t)*2+sin(2*PI*840*t)*1.5+sin(2*PI*2520*t)*0.4):d=6:s=48000', '-vf', 'transpose=2', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', '/tmp/raw.mp4'], stdin=subprocess.PIPE)
for i in range(N):
    s = np.sin(i / N * 4 * np.pi); f = Image.new('RGB', (W, H), (110, 120, 130)); f.paste(face, (int(-140 + 60 * s), 180))
    if 60 <= i < 110: # the face is covered for more than a second and a half
        for a in range(12):
            for b in range(14): ImageDraw.Draw(f).rectangle((160 + a * 34, 200 + b * 34, 194 + a * 34, 234 + b * 34), fill=(230, 230, 40) if (a + b) % 2 else (20, 20, 60))
    ImageDraw.Draw(f).rectangle((20, 20, 140, 80), fill=(255, 0, 0)); p.stdin.write(f.tobytes()) # red box marks the top left
p.stdin.close(); p.wait()
subprocess.run([ff, '-v', 'error', '-y', '-display_rotation', '270', '-i', '/tmp/raw.mp4', '-c', 'copy', sys.argv[1]], check=True)
