"""Writes a simple ball-shaped head with a few ARKit shapes, only for testing the app. With a second file name, the head also wears pink glasses and has shapes of its own, and that file gets a blue skin for it."""
import json, math, struct, sys, zlib
P, N, T, I = [], [], [], []
R, C = 24, 32
for r in range(R + 1):
    for c in range(C + 1):
        a, b = math.pi * r / R, 2 * math.pi * c / C
        n = (math.sin(a) * math.sin(b), math.cos(a), -math.sin(a) * math.cos(b))
        N += n; P += (n[0] * .11, .1 + n[1] * .14, n[2] * .12); T += (c / C, r / R)
for r in range(R):
    for c in range(C):
        q = r * (C + 1) + c; I += (q, q + 1, q + C + 1, q + 1, q + C + 2, q + C + 1)
V = len(P) // 3
jaw = [x for i in range(V) for x in (0, -.05 if P[i * 3 + 1] < .04 and P[i * 3 + 2] < 0 else 0, 0)]
smile = [x for i in range(V) for x in (P[i * 3] * .15 if P[i * 3 + 1] < .08 else 0, 0, 0)]
squares = lambda a, b: b''.join(b'\0' + b''.join(bytes(a if (x // 8 + y // 8) % 2 else b) for x in range(64)) for y in range(64))
ch = lambda t, d: struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d))
image = lambda px: b'\x89PNG\r\n\x1a\n' + ch(b'IHDR', struct.pack('>IIBBBBB', 64, 64, 8, 2, 0, 0, 0)) + ch(b'IDAT', zlib.compress(px)) + ch(b'IEND', b'')
png = image(squares((255, 106, 61), (255, 227, 200)))
blob, views, acc = b'', [], []
def add(d):
    global blob
    blob += b'\0' * (-len(blob) % 4); views.append({'buffer': 0, 'byteOffset': len(blob), 'byteLength': len(d)}); blob += d; return len(views) - 1
def put(v, t, c, n, f):
    acc.append({'bufferView': add(struct.pack('<%d%s' % (len(v), f), *v)), 'componentType': c, 'count': len(v) // n, 'type': t}); return len(acc) - 1
F = lambda v, t, n: put(v, t, 5126, n, 'f')
g = {'asset': {'version': '2.0'}, 'nodes': [{'name': 'head', 'children': [1, 2]}, {'name': 'eye.L', 'translation': [-.03, .12, -.1]}, {'name': 'eye.R', 'translation': [.03, .12, -.1]}, {'name': 'ball', 'mesh': 0, 'skin': 0}],
     'meshes': [{'primitives': [{'attributes': {'POSITION': F(P, 'VEC3', 3), 'NORMAL': F(N, 'VEC3', 3), 'TEXCOORD_0': F(T, 'VEC2', 2), 'JOINTS_0': put([0] * V * 4, 'VEC4', 5123, 4, 'H'), 'WEIGHTS_0': F([1, 0, 0, 0] * V, 'VEC4', 4)},
      'indices': put(I, 'SCALAR', 5125, 1, 'I'), 'material': 0, 'targets': [{'POSITION': F(jaw, 'VEC3', 3)}, {'POSITION': F(smile, 'VEC3', 3)}, {'POSITION': F(smile, 'VEC3', 3)}]}], 'extras': {'targetNames': ['jawOpen', 'mouthSmileLeft', 'mouthSmileRight']}}],
     'skins': [{'joints': [0], 'inverseBindMatrices': F([1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1], 'MAT4', 16)}], 'materials': [{'pbrMetallicRoughness': {'baseColorTexture': {'index': 0}}}], 'textures': [{'source': 0}], 'images': [{'mimeType': 'image/png', 'bufferView': add(png)}], 'accessors': acc, 'bufferViews': views}
if len(sys.argv) > 2:
    open(sys.argv[2], 'wb').write(image(squares((40, 90, 235), (215, 230, 255))))
    g['materials'][0]['name'] = 'Body'; g['materials'].append({'name': 'Frame', 'doubleSided': True, 'pbrMetallicRoughness': {'baseColorTexture': {'index': 1}}}); g['textures'].append({'source': 1})
    g['images'].append({'mimeType': 'image/png', 'bufferView': add(image(squares((235, 20, 210), (235, 20, 210))))})
    tall = [x for i in range(V) for x in (0, max(0, P[i * 3 + 1] - .16) * 1.5, 0)]  # pulls the top of the ball up
    # Only the first two are the avatar's own: the others belong to speech and to a mood, and the last one moves nothing.
    for name, d in (('Ears 1', tall), ('Hearts', smile), ('vrc.v_aa', jaw), ('Angry', smile), ('Still', [0] * V * 3)):
        g['meshes'][0]['extras']['targetNames'].append(name); g['meshes'][0]['primitives'][0]['targets'].append({'POSITION': F(d, 'VEC3', 3)})
    corners = [(x, y, z) for x in (-.09, .09) for y in (.1, .15) for z in (-.16, -.08)]; box = [0, 1, 3, 0, 3, 2, 4, 5, 7, 4, 7, 6, 0, 1, 5, 0, 5, 4, 2, 3, 7, 2, 7, 6, 0, 2, 6, 0, 6, 4, 1, 3, 7, 1, 7, 5]
    g['nodes'].append({'name': 'Glasses', 'mesh': 1, 'skin': 0}); g['meshes'].append({'primitives': [{'attributes': {'POSITION': F([v for c in corners for v in c], 'VEC3', 3), 'NORMAL': F([0, 0, -1] * 8, 'VEC3', 3), 'TEXCOORD_0': F([0, 0] * 8, 'VEC2', 2), 'JOINTS_0': put([0] * 32, 'VEC4', 5123, 4, 'H'), 'WEIGHTS_0': F([1, 0, 0, 0] * 8, 'VEC4', 4)}, 'indices': put(box, 'SCALAR', 5125, 1, 'I'), 'material': 1}]})
blob += b'\0' * (-len(blob) % 4); g['buffers'] = [{'byteLength': len(blob)}]; j = json.dumps(g).encode(); j += b' ' * (-len(j) % 4)
open(sys.argv[1], 'wb').write(struct.pack('<4sIIII', b'glTF', 2, 28 + len(j) + len(blob), len(j), 0x4E4F534A) + j + struct.pack('<II', len(blob), 0x004E4942) + blob)
