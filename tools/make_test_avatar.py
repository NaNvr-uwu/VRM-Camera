"""Writes a simple made-up avatar as FBX and as VRM, only for testing the import. Runs inside Blender: blender -b --python-exit-code 1 -P tools/make_test_avatar.py -- folder

It is built the way VRChat avatars are: the body and the head are one piece, held by bones, the face tracking shapes have VRChat's names,
the glasses are not held by the skin but hang on the head bone, and the textures lie beside the file."""
import json, math, os, struct, sys
import bpy
from mathutils import Matrix, Vector

out = sys.argv[sys.argv.index('--') + 1]; os.makedirs(out, exist_ok=True)

def picture(name, a, b):
    im = bpy.data.images.new(name, 64, 64); px = []
    for y in range(64):
        for x in range(64): px += [*(a if (x // 8 + y // 8) % 2 else b), 1]
    im.pixels = px; im.filepath_raw = os.path.join(out, name + '.png'); im.file_format = 'PNG'; im.save(); return im

def material(name, image, colour=(.8, .8, .8)):
    m = bpy.data.materials.new(name); m.use_nodes = True; s = m.node_tree.nodes['Principled BSDF']; s.inputs['Base Color'].default_value = (*colour, 1); m.diffuse_color = (*colour, 1)
    if image: t = m.node_tree.nodes.new('ShaderNodeTexImage'); t.image = image; m.node_tree.links.new(t.outputs['Color'], s.inputs['Base Color'])
    return m

def ball(points, faces, tags, middle, size, tag, r=16, c=24):
    first = len(points)
    for i in range(r + 1):
        for k in range(c):
            a, b = math.pi * i / r, 2 * math.pi * k / c
            points.append((middle[0] + size[0] * math.sin(a) * math.cos(b), middle[1] + size[1] * math.sin(a) * math.sin(b), middle[2] + size[2] * math.cos(a))); tags.append(tag)
    for i in range(r):
        for k in range(c): faces.append([first + i * c + k, first + (i + 1) * c + k, first + (i + 1) * c + (k + 1) % c, first + i * c + (k + 1) % c])

def make(names, eyes, scale=1.0, front=True):
    """`names` turns this script's names of shapes into those of the file; None leaves the shape out. The avatar looks along -Y, as in Blender, and its left is at +X."""
    bpy.ops.wm.read_factory_settings(use_empty=True)
    skin = material('Head_Mat', picture('Test_Head', (1, .42, .24), (1, .89, .78))); suit = material('Suit', picture('Test_Suit', (.1, .5, .2), (.1, .3, .1))); iris = material('Iris', None, (.1, .25, .9)); frame = material('Frame', picture('Test_Frame', (.92, .08, .82), (.92, .08, .82)))
    rig = bpy.data.objects.new('Armature', bpy.data.armatures.new('Armature')); bpy.context.collection.objects.link(rig); bpy.context.view_layer.objects.active = rig; bpy.ops.object.mode_set(mode='EDIT')
    bones = [('Hips', None, (0, 0, .9), (0, 0, 1)), ('Spine', 'Hips', (0, 0, 1), (0, 0, 1.3)), ('Neck', 'Spine', (0, 0, 1.36), (0, 0, 1.45)), ('Head', 'Neck', (0, 0, 1.45), (0, 0, 1.7)), ('Ear_L', 'Head', (.07, 0, 1.68), (.1, 0, 1.8)), ('Ear_R', 'Head', (-.07, 0, 1.68), (-.1, 0, 1.8)), ('LeftLeg', 'Hips', (.1, 0, .9), (.1, 0, .1))]
    if eyes: bones += [('Eye_L', 'Head', (.04, -.07, 1.58), (.04, -.12, 1.58)), ('Eye_R', 'Head', (-.04, -.07, 1.58), (-.04, -.12, 1.58))]
    for n, up, a, b in bones: e = rig.data.edit_bones.new(n); e.head = Vector(a); e.tail = Vector(b); e.parent = rig.data.edit_bones[up] if up else None
    bpy.ops.object.mode_set(mode='OBJECT')
    P, F, T = [], [], []
    ball(P, F, T, (0, 0, 1.1), (.2, .13, .32), 'Spine'); ball(P, F, T, (0, 0, 1.55), (.11, .11, .14), 'Head')
    for s, n in ((1, 'Ear_L'), (-1, 'Ear_R')): ball(P, F, T, (s * .085, 0, 1.73), (.03, .015, .075), n, 8, 10)
    for s, n in ((1, 'Eye_L'), (-1, 'Eye_R')): ball(P, F, T, (s * .04, -.07, 1.58), (.024, .035, .024), n, 10, 12)
    mesh = bpy.data.meshes.new('Body'); mesh.from_pydata(P, [], F); mesh.update(); body = bpy.data.objects.new('Body', mesh); bpy.context.collection.objects.link(body)
    for m in (suit, skin, iris): mesh.materials.append(m)
    uv = mesh.uv_layers.new(name='UVMap')
    for p in mesh.polygons:
        p.use_smooth = True; t = T[p.vertices[0]]; p.material_index = 0 if t == 'Spine' else 2 if t.startswith('Eye') else 1
        for l in p.loop_indices: v = P[mesh.loops[l].vertex_index]; uv.data[l].uv = ((v[0] + .2) * 2, (v[2] - .8) * 2)
    for i, t in enumerate(T):
        t = t if t in rig.data.bones else 'Head'
        for n, w in ((t, .8), ('Neck', .2)) if t == 'Head' and P[i][2] < 1.44 else ((t, 1),): (body.vertex_groups.get(n) or body.vertex_groups.new(name=n)).add([i], w, 'REPLACE')
    head = [t not in ('Spine', 'Eye_L', 'Eye_R') for t in T]; low = lambda v: v[2] < 1.5 and v[1] < 0; side = lambda v, s: v[0] * s > 0
    lid = lambda s: lambda v, i: (0, 0, -.04) if head[i] and side(v, s) and v[1] < -.05 and 1.57 < v[2] < 1.64 else None
    shapes = {'jaw': lambda v, i: (0, 0, -.05) if head[i] and low(v) else None, 'blinkL': lid(1), 'blinkR': lid(-1), 'body': lambda v, i: (v[0], 0, 0) if T[i] == 'Spine' else None, 'ears': lambda v, i: (0, 0, .5 * max(0, v[2] - 1.7)) if T[i].startswith('Ear') else None}
    for s, n in ((1, 'L'), (-1, 'R')):
        shapes['pull' + n] = lambda v, i, s=s: (s * .02, 0, 0) if head[i] and low(v) and side(v, s) else None; shapes['slant' + n] = lambda v, i, s=s: (0, 0, .02) if head[i] and low(v) and side(v, s) else None
        shapes['brow' + n] = lambda v, i, s=s: (0, 0, .02) if head[i] and side(v, s) and v[1] < 0 and 1.62 < v[2] < 1.68 else None
    body.shape_key_add(name='Basis')
    for k, f in shapes.items():
        if not names.get(k): continue
        b = body.shape_key_add(name=names[k]).data
        for i, v in enumerate(P): d = f(v, i); b[i].co = Vector(v) + Vector(d or (0, 0, 0))
    body.parent = rig; body.modifiers.new('Armature', 'ARMATURE').object = rig
    g = bpy.data.meshes.new('Glasses'); x, y, z = .09, .02, .03
    g.from_pydata([(a * x, b * y, c * z) for a in (-1, 1) for b in (-1, 1) for c in (-1, 1)], [], [(0, 1, 3, 2), (4, 6, 7, 5), (0, 4, 5, 1), (2, 3, 7, 6), (0, 2, 6, 4), (1, 5, 7, 3)]); g.materials.append(frame); g.uv_layers.new(name='UVMap')
    glasses = bpy.data.objects.new('Glasses', g); bpy.context.collection.objects.link(glasses); glasses.parent = rig; glasses.parent_type = 'BONE'; glasses.parent_bone = 'Head'; bpy.context.view_layer.update(); glasses.matrix_world = Matrix.Translation((0, -.13, 1.58))
    if not front: rig.rotation_euler[2] = 1.2
    rig.scale = (scale,) * 3; bpy.context.view_layer.update()

VRCHAT = {'jaw': 'JawOpen', 'blinkL': 'EyeClosedLeft', 'blinkR': 'EyeClosedRight', 'pullL': 'MouthCornerPullLeft', 'pullR': 'MouthCornerPullRight', 'slantL': 'MouthCornerSlantLeft', 'slantR': 'MouthCornerSlantRight', 'browL': 'BrowInnerUpLeft', 'browR': 'BrowInnerUpRight', 'body': 'Belly', 'ears': 'Ears long'}
ARKIT = {'jaw': 'jawOpen', 'blinkL': 'eyeBlink_L', 'blinkR': 'eyeBlink_R', 'pullL': 'mouthSmile_L', 'pullR': 'mouthSmile_R', 'slantL': 'mouthFrown_L', 'slantR': 'mouthFrown_R', 'browL': 'browOuterUp_L', 'browR': 'browOuterUp_R'}
fbx = lambda name, **more: bpy.ops.export_scene.fbx(filepath=os.path.join(out, name), add_leaf_bones=False, **more)
make(VRCHAT, True); fbx('avatar.fbx')
make(ARKIT, False, 100, False); fbx('other.fbx', path_mode='COPY', embed_textures=True, axis_forward='Y', axis_up='Z', apply_unit_scale=False)  # turned, in centimetres, no eye bones, textures inside
make({'body': 'Belly', 'ears': 'Smile'}, True); fbx('none.fbx')
make(VRCHAT, True); bpy.ops.export_scene.gltf(filepath=os.path.join(out, 'plain.glb'), export_format='GLB')
# A VRM is a GLB with notes about the person in it.
d = open(os.path.join(out, 'plain.glb'), 'rb').read(); n = struct.unpack('<I', d[12:16])[0]; g = json.loads(d[20:20 + n]); number = {x.get('name'): i for i, x in enumerate(g['nodes'])}
g['extensions'] = {'VRMC_vrm': {'specVersion': '1.0', 'humanoid': {'humanBones': {k: {'node': number[v]} for k, v in {'head': 'Head', 'leftEye': 'Eye_L', 'rightEye': 'Eye_R', 'hips': 'Hips'}.items()}}}}
j = json.dumps(g).encode(); j += b' ' * (-len(j) % 4); rest = d[20 + n:]
open(os.path.join(out, 'avatar.vrm'), 'wb').write(struct.pack('<4sIIII', b'glTF', 2, 20 + len(j) + len(rest), len(j), 0x4E4F534A) + j + rest)
