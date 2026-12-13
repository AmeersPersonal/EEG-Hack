"""Skin weights for the T-pose pigeon (pigeon/pigeon_tpose.blend). Run inside Blender:

    exec(open('/Users/sabakarazanashvili/Desktop/EEG-Hack/pigeon/skin_weights.py').read())

Why not automatic weights: heat weighting smeared each bone far along the limbs (arms and legs bent
like rubber) and gave touching pieces different weights (the feather hand came off the cuff, the neck
came out of the collar). Here every vertex, on every piece, reads one spatial field built from the
bone positions:
- each limb segment is rigid to its bone, blended over a few centimetres only at the joint;
- regions: arms (past the shoulder, at arm height), legs (below the belly, off the centre line),
  tail (behind, low), and the torso column (hips -> chest -> neck -> head by height);
- pieces that touch get identical weights where they touch, so they can never separate;
- at most 4 bones per vertex (glTF's limit), normalised.
"""
import bpy

PIGEON = bpy.data.objects['Pigeon']
NAMES = ['root', 'hips', 'chest', 'neck', 'head', 'jaw', 'tail1', 'tail2'] + [
    f'{b}_{s}' for s in 'RL' for b in ('shoulder', 'arm', 'fore', 'hand', 'thigh', 'shin', 'foot', 'wingfx', 'wingtip')]


def s(a, b, x):
    t = min(1, max(0, (x - a) / (b - a)))
    return t * t * (3 - 2 * t)


def torso(z):
    hc, cn, nh = s(0.42, 0.48, z), s(0.60, 0.655, z), s(0.685, 0.735, z)
    return {'hips': 1 - hc, 'chest': hc * (1 - cn), 'neck': cn * (1 - nh), 'head': cn * nh}


def field(co):
    x, y, z = co
    ax, sd = abs(x), ('R' if x > 0 else 'L')
    out = {}

    def add(wd, k=1.0):
        for n, v in wd.items():
            if v * k > 1e-4:
                out[n] = out.get(n, 0) + v * k

    arm_gate = s(0.15, 0.21, ax) * s(0.45, 0.49, z)
    leg_gate = (1 - s(0.19, 0.27, z)) * s(0.02, 0.05, ax) * (1 - s(0.04, 0.09, y))
    tail_gate = s(0.05, 0.10, y) * (1 - s(0.40, 0.45, z)) * (1 - arm_gate)
    rest = max(0.0, 1 - arm_gate - leg_gate - tail_gate)
    if arm_gate > 0:  # shoulder 0.05-0.18 | arm -0.33 | forearm -0.455 | hand (x distance from the centre)
        a_f, f_h = s(0.31, 0.35, ax), s(0.44, 0.47, ax)
        add({f'shoulder_{sd}': 1 - s(0.18, 0.21, ax), f'arm_{sd}': s(0.18, 0.21, ax) * (1 - a_f),
             f'fore_{sd}': a_f * (1 - f_h), f'hand_{sd}': f_h}, arm_gate)
    if leg_gate > 0:  # thigh above 0.14 | shin -0.06 | foot (height)
        t_s, s_f = 1 - s(0.125, 0.155, z), 1 - s(0.05, 0.075, z)
        add({f'thigh_{sd}': 1 - t_s, f'shin_{sd}': t_s * (1 - s_f), f'foot_{sd}': s_f}, leg_gate)
    if tail_gate > 0:
        t2 = s(0.15, 0.19, y)
        add({'tail1': 1 - t2, 'tail2': t2}, tail_gate)
    if rest > 0:
        add(torso(z), rest)
    return out


# The lower beak (modelled hanging open) and the floor of the mouth follow the jaw bone, so the beak can
# rest closed and open when he talks. Found by colour (orange beak / dark mouth) and position under the
# upper beak; the hinge region at the back blends into the head.
JAW_HINGE_Y = -0.125


def jaw_vertices(p):
    import numpy as np
    me = p.data
    mat = next(m for m in me.materials if m and m.use_nodes and any(n.type == 'TEX_IMAGE' for n in m.node_tree.nodes))
    img = next(n.image for n in mat.node_tree.nodes if n.type == 'TEX_IMAGE')
    W, H = img.size
    px = np.empty(W * H * 4, np.float32)
    img.pixels.foreach_get(px)
    px = px.reshape(H, W, 4)
    uv = me.uv_layers.active.data
    col = np.zeros((len(me.vertices), 3))
    cnt = np.zeros(len(me.vertices))
    for poly in me.polygons:
        for li in poly.loop_indices:
            vi = me.loops[li].vertex_index
            u, v = uv[li].uv
            col[vi] += px[min(H - 1, int(v * H)), min(W - 1, int(u * W)), :3]
            cnt[vi] += 1
    col /= np.maximum(cnt, 1)[:, None]
    out = {}
    for v in me.vertices:
        x, y, z = v.co
        c = col[v.index]
        beaky = (c[0] > 0.35 and c[0] > c[1] * 1.25 and c[0] > c[2] * 1.4) or c.sum() < 0.45  # warm (beak, mouth) or dark (mouth)
        if beaky and abs(x) < 0.055 and 0.78 < z < 0.846 and y < -0.11:
            out[v.index] = s(-0.11, -0.145, y)  # full jaw in front of the hinge, blends into the head behind it
    return out


def run():
    p = PIGEON
    for g in list(p.vertex_groups):
        p.vertex_groups.remove(g)
    groups = {n: p.vertex_groups.new(name=n) for n in NAMES}
    for v in p.data.vertices:
        w = field(v.co)
        best = sorted(w.items(), key=lambda kv: -kv[1])[:4]
        tot = sum(val for _, val in best) or 1
        for n, val in best:
            groups[n].add([v.index], val / tot, 'REPLACE')
    jaw = jaw_vertices(p)
    for i, w in jaw.items():
        groups['head'].add([i], 1 - w, 'REPLACE')
        groups['jaw'].add([i], w, 'REPLACE')
    return len(p.data.vertices), len(jaw)


result = {'weighted_vertices': run()}
