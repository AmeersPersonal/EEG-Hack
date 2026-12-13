"""Author every pigeon clip from key poses. Run inside Blender with pigeon/pigeon.blend open:

    exec(open('/Users/sabakarazanashvili/Desktop/EEG-Hack/pigeon/animate.py').read())

How the clips are built (game-animation practice):
- Pose to pose: each clip is a few key poses; in-betweens use auto-clamped cubic easing (slow in / slow out,
  no overshoot unless a key asks for it), like Blender's default Bezier handles.
- Overlap and follow-through: child bones trail their parent by a few frames (LAG), so heads, tails,
  forearms and wing tips drag and settle instead of moving in lock-step.
- Loops are evaluated cyclically, so the last frame flows into the first with no hitch.
- One-shots start and end on the neutral pose, so the website can blend between any two clips.
- The model is the T-pose pigeon (arms clear of the body); a neutral layer (BASE) lowers the arms to the sides
  and every clip is measured from that. He flies by flapping his sleeved arms.
  An IK helper is still here (baked to plain keys when used) but no clip needs it now.
- Every bone gets a quaternion key on every frame: no Euler flips, and what Blender shows is exactly
  what the glTF exporter writes.

Angles are degrees about the armature's axes, measured in the bone's own rest frame:
  pitch +  = tip forward / look down      yaw + = turn toward screen right      roll + = tilt toward screen right
  'raise'  = for arms/wings: + lifts the limb (sign handled per side)
"""
import math

import bpy
from mathutils import Matrix, Quaternion, Vector

FPS = 30
RIG = bpy.data.objects['PigeonRig']
PB = RIG.pose.bones
BONES = [b.name for b in RIG.data.bones]

# Follow-through: how many frames each bone trails the keys (per clip overrides allowed).
LAG = {'neck': 1, 'head': 2, 'tail1': 2, 'tail2': 4, 'fore_R': 1, 'fore_L': 1, 'hand_R': 2, 'hand_L': 2,
       'wingtip_R': 2, 'wingtip_L': 2, 'shin_R': 1, 'shin_L': 1, 'foot_R': 2, 'foot_L': 2}

REST_Q = {n: RIG.data.bones[n].matrix_local.to_quaternion() for n in BONES}
REST_M3 = {n: RIG.data.bones[n].matrix_local.to_3x3() for n in BONES}
SIDE = {n: (1 if n.endswith('_R') else -1 if n.endswith('_L') else 0) for n in BONES}
PROP_REST = Vector(RIG.data.bones['prop'].head_local)
HIDDEN = 0.01  # wing scale when folded away
# The rig's rest pose is a T-pose (arms straight out). Every clip is measured from this neutral standing
# pose instead: arms hanging at the sides with a soft elbow.
BASE = {'arm_R.raise': -75.0, 'arm_L.raise': -75.0, 'fore_R.raise': -8.0, 'fore_L.raise': -8.0,
        'jaw.pitch': -26.0}  # the model's beak is sculpted open: closed is the resting pose


def arm_quat(pitch=0.0, yaw=0.0, roll=0.0):
    qx = Quaternion((1, 0, 0), math.radians(pitch))
    qz = Quaternion((0, 0, 1), math.radians(yaw))
    qy = Quaternion((0, 1, 0), math.radians(roll))
    return qz @ qx @ qy


def local_quat(bone, pitch=0.0, yaw=0.0, roll=0.0, raise_=0.0):
    # 'raise' lifts a sideways limb: for a bone pointing to +X that is a negative roll, for -X positive.
    roll = roll - SIDE[bone] * raise_
    qr = REST_Q[bone]
    return qr.inverted() @ arm_quat(pitch, yaw, roll) @ qr


def local_vec(bone, v):
    return REST_M3[bone].transposed() @ Vector(v)


# ---------------------------------------------------------------- interpolation

def hermite_eval(keys, t, length, loop):
    """keys: sorted [(frame, value)]. Auto-clamped cubic: flat at extremes, smooth through the rest."""
    if not keys:
        return None
    if len(keys) == 1:
        return keys[0][1]
    if loop:
        t = t % length
        ext = [(f - length, v) for f, v in keys[-2:]] + keys + [(f + length, v) for f, v in keys[:2]]
        # keys at 0 and length are the same pose: drop the duplicate copies
        ext = sorted({round(f, 4): (f, v) for f, v in ext}.values())
    else:
        t = min(max(t, keys[0][0]), keys[-1][0])
        ext = keys
    for i in range(len(ext) - 1):
        f0, v0 = ext[i]
        f1, v1 = ext[i + 1]
        if f0 <= t <= f1:
            break
    else:
        return ext[-1][1]

    def tangent(j):
        if j <= 0 or j >= len(ext) - 1:
            return 0.0
        fp, vp = ext[j - 1]
        fc, vc = ext[j]
        fn, vn = ext[j + 1]
        if (vp - vc) * (vn - vc) >= 0:  # local extreme (or flat): ease in/out
            return 0.0
        m = (vn - vp) / (fn - fp)
        # clamp so the curve can't overshoot either neighbour
        lim = 3 * min(abs(vc - vp) / (fc - fp), abs(vn - vc) / (fn - fc))
        return max(-lim, min(lim, m))

    m0, m1 = tangent(i), tangent(i + 1)
    h = f1 - f0
    s = (t - f0) / h if h else 0.0
    h00 = 2 * s**3 - 3 * s**2 + 1
    h10 = s**3 - 2 * s**2 + s
    h01 = -2 * s**3 + 3 * s**2
    h11 = s**3 - s**2
    return h00 * v0 + h10 * h * m0 + h01 * v1 + h11 * h * m1


# ---------------------------------------------------------------- clip description
# A clip is {'length', 'loop', 'keys': [(frame, {channel: value})], 'lag': {...}, 'breathe': amp}.
# Channels:  '<bone>.pitch|yaw|roll|raise'  (degrees),  'root.x|y|z' (metres, armature space),
#   'squash' (+ = tall/thin, - = short/wide), 'wings' (1 open, 0 folded), 'ik_R.x|y|z', 'ik_L.x|y|z',
#   'ikw_R', 'ikw_L' (IK weight 0..1), 'prop.x|y|z', 'propfollow' (0 = keyed prop, 1 = between the hands,
#   2 = right hand).

def K(frame, **ch):
    return (frame, {k.replace('__', '.'): v for k, v in ch.items()})


def channels_of(clip):
    out = {}
    for f, ch in clip['keys']:
        for name, v in ch.items():
            out.setdefault(name, []).append((f, v))
    for name in out:
        out[name].sort()
    return out


DEFAULT = {'squash': 0.0, 'wings': 0.0, 'ikw_R': 0.0, 'ikw_L': 0.0, 'propfollow': 0.0}


def sample(clip, chans, name, t, lag=0):
    keys = chans.get(name)
    if not keys:
        return DEFAULT.get(name, 0.0)
    return hermite_eval(keys, t - lag, clip['length'], clip['loop'])


# ---------------------------------------------------------------- IK helpers

def ensure_ik():
    for side in ('R', 'L'):
        tname = f'ikt_{side}'
        tgt = bpy.data.objects.get(tname) or bpy.data.objects.new(tname, None)
        if tgt.name not in bpy.context.scene.collection.objects:
            bpy.context.scene.collection.objects.link(tgt)
        pb = PB[f'hand_{side}']
        con = pb.constraints.get('IK') or pb.constraints.new('IK')
        con.name = 'IK'
        con.target = tgt
        con.chain_count = 3
        con.use_tail = True
        con.use_stretch = False
        con.influence = 0.0


def remove_ik():
    for side in ('R', 'L'):
        pb = PB[f'hand_{side}']
        c = pb.constraints.get('IK')
        if c:
            pb.constraints.remove(c)
        o = bpy.data.objects.get(f'ikt_{side}')
        if o:
            bpy.data.objects.remove(o, do_unlink=True)


# ---------------------------------------------------------------- pose one frame

ANGLES = ('pitch', 'yaw', 'roll', 'raise')


def pose_frame(clip, chans, t):
    lag = dict(LAG)
    lag.update(clip.get('lag', {}))
    for pb in PB:
        pb.location = (0, 0, 0)
        pb.scale = (1, 1, 1)
    # FK rotations
    for b in BONES:
        if b in ('prop',):
            continue
        lg = lag.get(b, 0)
        vals = {a: sample(clip, chans, f'{b}.{a}', t, lg) + BASE.get(f'{b}.{a}', 0.0) for a in ANGLES}
        PB[b].rotation_quaternion = local_quat(b, vals['pitch'], vals['yaw'], vals['roll'], vals['raise'])
    # breathing layer (chest + a little shoulder)
    amp = clip.get('breathe', 1.2)
    if amp:
        period = clip.get('breath_period') or (clip['length'] / max(1, round(clip['length'] / 75)) if clip['loop'] else 75)
        s = math.sin(2 * math.pi * t / period)
        PB['chest'].rotation_quaternion = PB['chest'].rotation_quaternion @ local_quat('chest', -amp * s)
        for sd in ('R', 'L'):
            PB[f'shoulder_{sd}'].rotation_quaternion = PB[f'shoulder_{sd}'].rotation_quaternion @ local_quat(f'shoulder_{sd}', raise_=amp * 0.8 * s)
    # root translation + squash/stretch (volume-preserving, from the feet)
    rv = Vector((sample(clip, chans, 'root.x', t), sample(clip, chans, 'root.y', t), sample(clip, chans, 'root.z', t)))
    PB['root'].location = local_vec('root', rv)
    sq = sample(clip, chans, 'squash', t)
    tall = 1 + sq
    wide = 1 / math.sqrt(max(0.2, tall))
    PB['root'].scale = (wide, tall, wide)  # root's local Y is world up
    # wings fold away (scale) when not flying
    w = min(1.0, max(HIDDEN, sample(clip, chans, 'wings', t)))
    for sd in ('R', 'L'):
        PB[f'wingfx_{sd}'].scale = (w, w, w)
    # IK arm targets
    for sd in ('R', 'L'):
        wgt = min(1.0, max(0.0, sample(clip, chans, f'ikw_{sd}', t)))
        PB[f'hand_{sd}'].constraints['IK'].influence = wgt
        if wgt > 0:
            bpy.data.objects[f'ikt_{sd}'].location = RIG.matrix_world @ Vector(
                (sample(clip, chans, f'ik_{sd}.x', t), sample(clip, chans, f'ik_{sd}.y', t), sample(clip, chans, f'ik_{sd}.z', t)))


def bake_ik_and_prop(clip, chans, t):
    """Evaluate IK, then turn its result into plain FK rotations (and place the parcel bone)."""
    bpy.context.view_layer.update()
    arms = ['arm', 'fore', 'hand']
    locals_ = {}
    for sd in ('R', 'L'):
        if PB[f'hand_{sd}'].constraints['IK'].influence > 0:
            for a in arms:
                pb = PB[f'{a}_{sd}']
                locals_[pb.name] = RIG.convert_space(pose_bone=pb, matrix=pb.matrix, from_space='POSE', to_space='LOCAL')
    hand_tips = {sd: Vector(PB[f'hand_{sd}'].tail) for sd in ('R', 'L')}  # pose space, after IK
    for sd in ('R', 'L'):
        PB[f'hand_{sd}'].constraints['IK'].influence = 0.0
    for a in arms:  # parent first
        for sd in ('R', 'L'):
            n = f'{a}_{sd}'
            if n in locals_:
                PB[n].rotation_quaternion = locals_[n].to_quaternion()
                bpy.context.view_layer.update()
    # parcel bone
    follow = sample(clip, chans, 'propfollow', t)
    keyed = Vector((sample(clip, chans, 'prop.x', t) or PROP_REST.x, sample(clip, chans, 'prop.y', t) or PROP_REST.y,
                    sample(clip, chans, 'prop.z', t) or PROP_REST.z)) if 'prop.z' in chans else PROP_REST.copy()
    between = (hand_tips['R'] + hand_tips['L']) / 2 + Vector((0, -0.08, 0.02))
    in_right = hand_tips['R'] + Vector((0, -0.06, 0.03))
    if follow <= 1:
        target = keyed.lerp(between, max(0.0, follow))
    else:
        target = between.lerp(in_right, min(1.0, follow - 1))
    # prop's parent is root; express the target in root's posed space
    root_m = PB['root'].matrix
    rest = RIG.data.bones['prop'].matrix_local
    root_rest = RIG.data.bones['root'].matrix_local
    local_rest = root_rest.inverted() @ rest
    want = root_m.inverted() @ Matrix.Translation(target) @ rest.to_3x3().to_4x4()
    delta = local_rest.inverted() @ want
    PB['prop'].location = delta.to_translation()
    PB['prop'].rotation_quaternion = (1, 0, 0, 0)
    PB['prop'].scale = (1, 1, 1)


# ---------------------------------------------------------------- write one clip

def build(name, clip):
    chans = channels_of(clip)
    n = clip['length']
    old = bpy.data.actions.get(name)
    if old:
        bpy.data.actions.remove(old)
    act = bpy.data.actions.new(name)
    act.use_fake_user = True
    RIG.animation_data_create()
    RIG.animation_data.action = act
    slot = RIG.animation_data.action_slot
    frames = list(range(0, n + 1))
    data = {}
    prev_q = {}
    for f in frames:
        pose_frame(clip, chans, f)
        bake_ik_and_prop(clip, chans, f)
        for b in BONES:
            pb = PB[b]
            q = Quaternion(pb.rotation_quaternion)
            if b in prev_q and prev_q[b].dot(q) < 0:
                q.negate()  # keep the shortest path between neighbouring keys
            prev_q[b] = q
            data.setdefault((b, 'rotation_quaternion'), []).append(tuple(q))
            data.setdefault((b, 'location'), []).append(tuple(pb.location))
            data.setdefault((b, 'scale'), []).append(tuple(pb.scale))
    RIG.animation_data.action = None
    # write every channel as dense keys
    if not act.layers:
        layer = act.layers.new('Layer')
        strip = layer.strips.new(type='KEYFRAME')
    else:
        strip = act.layers[0].strips[0]
    if not act.slots:
        s = act.slots.new(id_type='OBJECT', name=RIG.name)
    else:
        s = act.slots[0]
    bag = strip.channelbag(s, ensure=True)
    for (b, prop), vals in data.items():
        dims = len(vals[0])
        for i in range(dims):
            series = [v[i] for v in vals]
            if prop != 'rotation_quaternion' and max(series) - min(series) < 1e-6 and abs(series[0] - (1.0 if prop == 'scale' else 0.0)) < 1e-6:
                continue  # rest value all the way: no curve needed
            fc = bag.fcurves.new(f'pose.bones["{b}"].{prop}', index=i, group_name=b)
            fc.keyframe_points.add(len(frames))
            co = []
            for f, v in zip(frames, series):
                co += [f, v]
            fc.keyframe_points.foreach_set('co', co)
            for k in fc.keyframe_points:
                k.interpolation = 'LINEAR'
            fc.update()
    act.frame_range = (0, n)
    act.use_frame_range = True
    act.use_cyclic = clip['loop']
    return act


# ================================================================= the clips (30 fps)

FLY_BODY = dict(hips__pitch=38, chest__pitch=6, neck__pitch=-28, head__pitch=-16, tail1__pitch=-18, tail2__pitch=-8,
                thigh_R__pitch=55, thigh_L__pitch=55, shin_R__pitch=-35, shin_L__pitch=-35, foot_R__pitch=45, foot_L__pitch=45)


TIE = (0.04, -0.30, 0.625)     # just in front of the bow tie
SHADES = (0.035, -0.27, 0.875)  # bridge of the sunglasses
WATCH = (-0.07, -0.33, 0.53)    # left wrist held up in front of the chest


def arms(r=0.0, l=0.0, gun=0.0):
    """From arms hanging at the sides: 1 = hands come forward to the belly; gun = right arm points forward."""
    out = {}
    for sd, k in (('R', r), ('L', l)):
        if k is None:
            continue
        side = 1 if sd == 'R' else -1
        out[f'arm_{sd}__pitch'] = -34 * k
        out[f'arm_{sd}__yaw'] = -side * 22 * k
        out[f'arm_{sd}__raise'] = 6 * k
        out[f'fore_{sd}__pitch'] = -55 * k
        out[f'fore_{sd}__yaw'] = -side * 62 * k
    if gun:
        out['arm_R__pitch'] = out.get('arm_R__pitch', 0) - 80 * gun
        out['arm_R__yaw'] = out.get('arm_R__yaw', 0) - 10 * gun
        out['fore_R__pitch'] = out.get('fore_R__pitch', 0) - 12 * gun
    return out


def wingflap(up, tip=None):
    """Flap with the arms: up = degrees above horizontal (-75 = hanging at the sides). tip bends the forearm."""
    tip = up * 0.4 if tip is None else tip
    return dict(arm_R__raise=75 + up, arm_L__raise=75 + up, fore_R__raise=8 + tip, fore_L__raise=8 + tip)


CLIPS = {
    # Standing loop: breathing, a weight shift from foot to foot, a drifting head, tail lagging behind.
    'idle': dict(length=90, loop=True, breathe=1.3, lag={'tail1': 6, 'tail2': 10}, keys=[
        K(0, hips__roll=-1.6, root__x=-0.004, head__yaw=0, head__pitch=0, head__roll=0, tail1__yaw=-3, neck__yaw=0),
        K(30, head__yaw=5, head__roll=2.5, neck__yaw=2),
        K(45, hips__roll=1.6, root__x=0.004, head__pitch=-2.5, tail1__yaw=3),
        K(62, head__yaw=-4, head__roll=-2, neck__yaw=-2),
        K(90, hips__roll=-1.6, root__x=-0.004, head__yaw=0, head__pitch=0, head__roll=0, tail1__yaw=-3, neck__yaw=0),
    ]),
    # Two pigeon head-thrusts: the neck pushes forward while the head stays level, the chest dips with it.
    'bob': dict(length=32, loop=False, lag={'head': 0, 'neck': 0, 'chest': 1}, keys=[
        K(0, neck__pitch=0, head__pitch=0, chest__pitch=0, squash=0),
        K(4, neck__pitch=-7, head__pitch=6),
        K(9, neck__pitch=20, head__pitch=-18, chest__pitch=4, squash=-0.02),
        K(15, neck__pitch=0, head__pitch=0, chest__pitch=0, squash=0),
        K(19, neck__pitch=-5, head__pitch=4),
        K(24, neck__pitch=16, head__pitch=-14, chest__pitch=3, squash=-0.015),
        K(32, neck__pitch=0, head__pitch=0, chest__pitch=0, squash=0),
    ]),
    # The head leads, the neck and body follow late; a curious tilt on each look; settles back.
    'look_around': dict(length=100, loop=False, lag={'head': 0, 'neck': 2, 'chest': 5, 'hips': 7, 'tail1': 9, 'tail2': 12}, keys=[
        K(0, head__yaw=0, head__roll=0, head__pitch=0, neck__yaw=0, chest__yaw=0, hips__yaw=0, tail1__yaw=0),
        K(6, head__yaw=-5, head__pitch=2),
        K(18, head__yaw=40, head__roll=-9, head__pitch=-4, neck__yaw=12, chest__yaw=9, hips__yaw=3, tail1__yaw=-6),
        K(40, head__yaw=36, head__roll=-6, head__pitch=-2),
        K(46, head__yaw=44, head__pitch=-5),
        K(54, head__yaw=-44, head__roll=9, head__pitch=-3, neck__yaw=-12, chest__yaw=-10, hips__yaw=-3, tail1__yaw=6),
        K(76, head__yaw=-40, head__roll=6, head__pitch=-1),
        K(90, head__yaw=0, head__roll=0, head__pitch=2, neck__yaw=0, chest__yaw=0, hips__yaw=0, tail1__yaw=0),
        K(100, head__pitch=0),
    ]),
    # Fixes the bow tie: the right hand comes up to it (IK), two little tugs, then a proud chin-up.
    'fix_tie': dict(length=84, loop=False, keys=[
        K(0, ikw_R=0, ik_R__x=TIE[0], ik_R__y=TIE[1], ik_R__z=TIE[2], head__pitch=0, head__yaw=0, head__roll=0, chest__pitch=0, chest__roll=0, squash=0),
        K(6, chest__pitch=3, head__pitch=5),
        K(18, ikw_R=1, head__pitch=17, head__yaw=-5),
        K(24, ik_R__x=TIE[0] + 0.035, ik_R__z=TIE[2] - 0.012, squash=-0.01),
        K(29, ik_R__x=TIE[0], ik_R__z=TIE[2], squash=0),
        K(34, ik_R__x=TIE[0] + 0.035, ik_R__z=TIE[2] - 0.012, squash=-0.01),
        K(40, ik_R__x=TIE[0], ik_R__z=TIE[2], squash=0, ikw_R=1, head__pitch=15),
        K(54, ikw_R=0, head__pitch=-8, head__yaw=8, head__roll=6, chest__pitch=-4, chest__roll=3, squash=0.02),
        K(70, head__pitch=-4, head__yaw=4, head__roll=3, chest__pitch=-2, chest__roll=1, squash=0),
        K(84, head__pitch=0, head__yaw=0, head__roll=0, chest__pitch=0, chest__roll=0),
    ]),
    # Pushes the shades up the beak with one finger-feather, then a cool chin lift.
    'push_glasses': dict(length=70, loop=False, keys=[
        K(0, ikw_R=0, ik_R__x=SHADES[0], ik_R__y=SHADES[1], ik_R__z=SHADES[2] - 0.05, head__pitch=0, head__yaw=0, head__roll=0, chest__pitch=0, squash=0),
        K(16, ikw_R=1, head__pitch=8, squash=-0.015),
        K(22, ik_R__z=SHADES[2], head__pitch=4),
        K(28, ik_R__z=SHADES[2] + 0.025, head__pitch=-10, head__yaw=8, head__roll=6, chest__pitch=-3, squash=0.02),
        K(36, ikw_R=1, ik_R__z=SHADES[2] + 0.025),
        K(50, ikw_R=0, head__pitch=-5, head__yaw=4, head__roll=3, chest__pitch=-1, squash=0),
        K(70, head__pitch=0, head__yaw=0, head__roll=0, chest__pitch=0),
    ]),
    # Anticipation up, then the whole body tips into two pecks, overshoots on the way back up.
    'peck': dict(length=48, loop=False, lag={'tail1': 3, 'tail2': 5}, keys=[
        K(0, hips__pitch=0, chest__pitch=0, neck__pitch=0, head__pitch=0, tail1__pitch=0, root__y=0),
        K(6, hips__pitch=-6, chest__pitch=-4, neck__pitch=-6, head__pitch=4),
        K(14, hips__pitch=28, chest__pitch=14, neck__pitch=24, head__pitch=12, tail1__pitch=-16, root__y=-0.02),
        K(18, neck__pitch=12, head__pitch=4),
        K(22, neck__pitch=26, head__pitch=14, hips__pitch=30),
        K(26, neck__pitch=14, head__pitch=5),
        K(38, hips__pitch=-3, chest__pitch=-2, neck__pitch=-5, head__pitch=-3, tail1__pitch=3, root__y=0),
        K(48, hips__pitch=0, chest__pitch=0, neck__pitch=0, head__pitch=0, tail1__pitch=0),
    ]),
    # Head turns to the shoulder, quick nibbles, then a shake to fluff up.
    'preen': dict(length=88, loop=False, lag={'head': 0, 'neck': 2, 'chest': 4}, keys=[
        K(0, head__yaw=0, head__pitch=0, head__roll=0, neck__yaw=0, chest__yaw=0, shoulder_R__raise=0, squash=0),
        K(8, head__yaw=-6),
        K(22, head__yaw=58, head__pitch=26, head__roll=-14, neck__yaw=20, chest__yaw=10, shoulder_R__raise=12),
        K(28, head__pitch=33), K(31, head__pitch=24), K(34, head__pitch=33), K(37, head__pitch=24),
        K(40, head__pitch=33), K(44, head__pitch=26),
        K(54, head__yaw=56, shoulder_R__raise=12),
        K(62, head__yaw=0, head__pitch=-4, head__roll=9, neck__yaw=0, chest__yaw=0, shoulder_R__raise=0, squash=0.03),
        K(66, head__roll=-9, squash=-0.02), K(70, head__roll=6, squash=0.01), K(74, head__roll=-3),
        K(80, head__roll=0, head__pitch=0, squash=0),
        K(88, head__yaw=0, head__pitch=0, head__roll=0),
    ]),
    # Impatient foot tap, weight on the other leg, a bored look.
    'tap_foot': dict(length=30, loop=True, breathe=1.0, keys=[
        K(0, foot_R__pitch=0, hips__roll=-2.5, root__z=0, head__yaw=-8, head__pitch=-3, chest__roll=1),
        K(6, foot_R__pitch=-22, root__z=0.003),
        K(10, foot_R__pitch=0, root__z=-0.004),
        K(15, foot_R__pitch=0, root__z=0),
        K(21, foot_R__pitch=-22, root__z=0.003),
        K(25, foot_R__pitch=0, root__z=-0.004),
        K(30, foot_R__pitch=0, root__z=0),
    ]),
    # Left wrist comes up in front of the chest (IK), a look at the watch, an annoyed shake, a sigh.
    'check_watch': dict(length=90, loop=False, keys=[
        K(0, ikw_L=0, ik_L__x=WATCH[0], ik_L__y=WATCH[1], ik_L__z=WATCH[2], head__pitch=0, head__yaw=0, head__roll=0, chest__pitch=0, squash=0),
        K(16, ikw_L=1, head__pitch=22, head__yaw=-14, head__roll=-4),
        K(36, head__pitch=20),
        K(42, head__yaw=-20), K(46, head__yaw=-8), K(50, head__yaw=-19), K(54, head__yaw=-11),
        K(60, ikw_L=1, head__pitch=12),
        K(72, ikw_L=0, head__pitch=-4, head__yaw=0, head__roll=0, chest__pitch=5, squash=-0.02),
        K(82, chest__pitch=-1, squash=0.005),
        K(90, head__pitch=0, chest__pitch=0, squash=0),
    ]),
    # Asleep standing: head drooped, slow deep breaths, the head nods with them.
    'nap': dict(length=120, loop=True, breathe=0, lag={'neck': 6, 'head': 10}, keys=[
        K(0, chest__pitch=5, hips__pitch=3, neck__pitch=22, head__pitch=16, head__roll=6, squash=0, tail1__pitch=4),
        K(60, chest__pitch=9, neck__pitch=26, head__pitch=20, head__roll=8, squash=0.012),
        K(120, chest__pitch=5, hips__pitch=3, neck__pitch=22, head__pitch=16, head__roll=6, squash=0, tail1__pitch=4),
    ]),
    # Strut with the classic pigeon head-bob (one thrust per step).
    'walk': dict(length=24, loop=True, breathe=0, lag={'head': 0, 'neck': 0}, keys=[
        K(0, thigh_R__pitch=-20, thigh_L__pitch=20, shin_R__pitch=0, shin_L__pitch=-25, hips__roll=-3, root__z=0, neck__pitch=12, head__pitch=-12),
        K(6, shin_L__pitch=0, root__z=0.015, neck__pitch=-6, head__pitch=6),
        K(12, thigh_R__pitch=20, thigh_L__pitch=-20, shin_R__pitch=-25, shin_L__pitch=0, hips__roll=3, root__z=0, neck__pitch=12, head__pitch=-12),
        K(18, shin_R__pitch=0, root__z=0.015, neck__pitch=-6, head__pitch=6),
        K(24, thigh_R__pitch=-20, thigh_L__pitch=20, shin_R__pitch=0, shin_L__pitch=-25, hips__roll=-3, root__z=0, neck__pitch=12, head__pitch=-12),
    ]),
    # Flight: body level, legs tucked; fast downstroke (6 f), slower upstroke (10 f); the body rises on the
    # downstroke; wing tips trail the wing.
    'fly': dict(length=16, loop=True, breathe=0, lag={'root': 1, 'fore_R': 2, 'fore_L': 2, 'hand_R': 3, 'hand_L': 3}, keys=[
        K(0, wings=1, root__z=-0.02, **FLY_BODY, **wingflap(48, 30)),
        K(6, root__z=0.025, **wingflap(-42, -34)),
        K(16, wings=1, root__z=-0.02, **FLY_BODY, **wingflap(48, 30)),
    ]),
    # Flared braking flap, legs reach down, squash on touchdown, wings fold along the body and tuck away.
    'land': dict(length=34, loop=False, keys=[
        K(0, wings=1, root__z=0, squash=0, **FLY_BODY, **wingflap(48, 30)),
        K(5, root__z=0.03, hips__pitch=18, neck__pitch=-14, head__pitch=-8, thigh_R__pitch=-8, thigh_L__pitch=-8,
          shin_R__pitch=0, shin_L__pitch=0, foot_R__pitch=-10, foot_L__pitch=-10, tail1__pitch=-24, **wingflap(-38, -30)),
        K(10, root__z=0.012, hips__pitch=6, **wingflap(52, 36)),
        K(14, root__z=0, squash=-0.08, hips__pitch=12, chest__pitch=8, neck__pitch=10, head__pitch=-8,
          thigh_R__pitch=0, thigh_L__pitch=0, foot_R__pitch=0, foot_L__pitch=0, tail1__pitch=6, **wingflap(10, -10)),
        K(19, squash=0.03, hips__pitch=-3, chest__pitch=-2, neck__pitch=-4, head__pitch=4, tail1__pitch=-3, **wingflap(-25, -15)),
        K(23, **wingflap(-62, -6)),
        K(28, **wingflap(-75, 0)),
        K(30, squash=0, hips__pitch=0, chest__pitch=0, neck__pitch=0, head__pitch=0, tail1__pitch=0),
        K(34, root__z=0, squash=0, tail2__pitch=0, shin_R__pitch=0, shin_L__pitch=0, **wingflap(-75, 0)),
    ]),
    # Springs up from below the edge, stretch, squash on landing, one happy flap, a cheeky head tilt.
    'pop_up': dict(length=36, loop=False, keys=[
        K(0, root__z=-0.7, squash=0.12, hips__pitch=0, head__pitch=0, head__yaw=0, head__roll=0, **wingflap(-75, 0)),
        K(7, root__z=0.14, squash=0.08, wings=1, **wingflap(50, 30)),
        K(10, **wingflap(-30, -26)),
        K(13, root__z=0, squash=-0.08, head__pitch=10, **wingflap(42, 28)),
        K(17, squash=0.025, head__pitch=-6, **wingflap(-24, -16)),
        K(21, **wingflap(-62, -6)),
        K(25, squash=0, **wingflap(-75, 0)),
        K(27, head__yaw=9, head__roll=7, head__pitch=-3, jaw__pitch=14),
        K(33, jaw__pitch=0),
        K(36, root__z=0, squash=0, head__pitch=0, head__yaw=0, head__roll=0, **wingflap(-75, 0)),
    ]),
    # Talking: the beak chatters open and shut with small nods (played when the concierge posts a message).
    'talk': dict(length=40, loop=False, lag={'head': 1}, keys=[
        K(0, jaw__pitch=0, head__pitch=0, head__roll=0, neck__pitch=0),
        K(5, jaw__pitch=20, head__pitch=-4, neck__pitch=-2),
        K(9, jaw__pitch=5, head__pitch=2),
        K(13, jaw__pitch=17, head__roll=3, head__pitch=-3),
        K(17, jaw__pitch=3, head__pitch=1),
        K(22, jaw__pitch=19, head__roll=-3, head__pitch=-5, neck__pitch=2),
        K(27, jaw__pitch=6),
        K(31, jaw__pitch=12, head__pitch=-2),
        K(36, jaw__pitch=0, head__pitch=0, head__roll=0, neck__pitch=0),
        K(40, jaw__pitch=0),
    ]),
    # Crouch, both hands forward to the parcel on the ground (contact at frame 11), lift it to the belly.
    'grab': dict(length=36, loop=False, keys=[
        K(0, hips__pitch=0, chest__pitch=0, neck__pitch=0, head__pitch=0, root__z=0, squash=0, **arms(0, 0),
          propfollow=0, prop__x=0, prop__y=-0.5, prop__z=0.08),
        K(4, hips__pitch=-4, chest__pitch=-3),
        K(11, hips__pitch=34, chest__pitch=20, neck__pitch=6, head__pitch=-14, root__z=-0.04, squash=-0.04, **arms(1.1, 1.1), propfollow=0),
        K(14, propfollow=1),
        K(17, hips__pitch=30, root__z=-0.03),
        K(26, hips__pitch=-4, chest__pitch=-3, neck__pitch=-2, head__pitch=2, root__z=0, squash=0.02, **arms(1, 1)),
        K(32, hips__pitch=0, chest__pitch=0, neck__pitch=0, head__pitch=0, squash=0),
        K(36, **arms(1, 1), propfollow=1),
    ]),
    # Wind-up (twist back, right arm up), fast overhand throw released at frame 15, follow-through, settle.
    'throw': dict(length=40, loop=False, lag={'chest': 1, 'neck': 2, 'head': 3}, keys=[
        K(0, **arms(1, 1), propfollow=1, hips__yaw=0, chest__yaw=0, hips__pitch=0, chest__pitch=0, head__pitch=0, head__yaw=0, squash=0),
        K(3, propfollow=2),
        K(9, arm_R__pitch=-160, arm_R__yaw=0, arm_R__raise=8, fore_R__pitch=-55, fore_R__yaw=0, **arms(None, 0),
          hips__yaw=-8, chest__yaw=-18, hips__pitch=-7, chest__pitch=-5, head__pitch=-6, head__yaw=-6, squash=0.03),
        K(15, arm_R__pitch=-85, arm_R__raise=4, fore_R__pitch=-5, hips__yaw=6, chest__yaw=18, hips__pitch=12, chest__pitch=8,
          head__pitch=-12, head__yaw=4, squash=-0.03),
        K(21, arm_R__pitch=-35, arm_R__yaw=-20, arm_R__raise=0, fore_R__pitch=-40, chest__yaw=22, hips__pitch=8),
        K(30, arm_R__pitch=0, arm_R__yaw=0, arm_R__raise=0, fore_R__pitch=0, fore_R__yaw=0, hips__yaw=-2, chest__yaw=-4, hips__pitch=-2, chest__pitch=-1, head__pitch=2, squash=0.01),
        K(36, hips__yaw=0, chest__yaw=0, hips__pitch=0, chest__pitch=0, head__pitch=0, head__yaw=0, squash=0),
        K(40, propfollow=2),
    ]),
}


def run(only=None):
    scene = bpy.context.scene
    scene.render.fps = FPS
    keep_action = RIG.animation_data.action if RIG.animation_data else None
    ensure_ik()
    built = []
    try:
        for name, clip in CLIPS.items():
            if only and name not in only:
                continue
            build(name, clip)
            built.append(name)
    finally:
        remove_ik()
        for pb in PB:
            pb.location = (0, 0, 0)
            pb.rotation_quaternion = (1, 0, 0, 0)
            pb.scale = (1, 1, 1)
        if RIG.animation_data:
            RIG.animation_data.action = keep_action
    return built


if __name__ == '__main__' or 'ANIMATE_ONLY' in globals():
    result = {'built': run(globals().get('ANIMATE_ONLY'))}
