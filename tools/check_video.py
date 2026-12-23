"""Prints what is inside a recorded video and saves one picture from its middle."""
import av, sys
c = av.open(sys.argv[1]); v = c.streams.video[0]; sound = c.streams.audio
t = [float(p.pts * p.time_base) for p in c.demux(v) if p.pts is not None]
c.seek(0); a = [float(p.pts * p.time_base) for p in c.demux(sound[0]) if p.pts is not None] if sound else []
gaps = [y - x for x, y in zip(sorted(t), sorted(t)[1:])]
print('VIDEO', v.codec_context.name, v.width, 'x', v.height, len(t), 'pictures from', round(min(t), 3), 'to', round(max(t), 3), 'longest gap', round(max(gaps or [0]), 3), '| sound', len(a), 'pieces', (round(min(a), 3), round(max(a), 3)) if a else 'none')
if len(a) < 20 or max(a) < max(t) * .7: sys.exit('THE VIDEO HAS NO PROPER SOUND')
c = av.open(sys.argv[1]); f = list(c.decode(video=0)); f[len(f) // 2].to_image().save(sys.argv[2])
# A black or flat picture means the drawing never reached the video.
from PIL import ImageStat
for k in (0, len(f) // 2, len(f) - 1):
    st = ImageStat.Stat(f[k].to_image().convert('L')); print('PICTURE', k, 'brightness', round(st.mean[0]), 'contrast', round(st.stddev[0]))
    if st.mean[0] < 12 or st.stddev[0] < 4: sys.exit('THE VIDEO IS BLACK OR EMPTY')
# How much fine detail each part of the video has: blurred pictures have almost none.
import numpy as np
def fine(k): g = np.asarray(f[k].to_image().convert('L'), float); return round(float(np.abs(np.diff(g, axis=1)).mean()), 2)
print('DETAIL', [fine(k) for k in range(0, len(f), max(1, len(f) // 18))])
if len(sys.argv) > 3: f[int(sys.argv[3])].to_image().save(sys.argv[2])
