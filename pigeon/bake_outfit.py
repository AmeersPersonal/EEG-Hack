"""Turn a Tripo retexture of the pigeon into an outfit texture for the rigged web pigeon.

Run inside Blender with pigeon/pigeon_tpose.blend open (the T-pose pigeon the site uses) (Blender MCP, or the Scripting tab):

    OUTFIT_GLB = '/path/to/tripo_retexture.glb'   # Tripo "Retexture" of the same pigeon
    OUTFIT_ID = 'chef'                            # file name: frontend/public/outfits/chef.jpg
    exec(open('/Users/.../EEG-Hack/pigeon/bake_outfit.py').read())

How: the retextured model has the same shape as the original Tripo pigeon, so it is lined up with
our rigged mesh (in rest pose) and its colours are baked onto our mesh's own UVs. That works even
if Tripo changed the UV layout. Then the ambient-occlusion bake (pigeon_tpose_ao.png) is multiplied in,
the same shading the tux texture has, so every outfit is lit the same on the website.
"""
import os

import bmesh
import bpy
import numpy as np
from mathutils import Vector

ROOT = os.path.dirname(bpy.data.filepath)
WEB_OUT = os.path.join(ROOT, '..', 'frontend', 'public', 'outfits')
SIZE = 2048
AO_FILE = 'pigeon_tpose_ao.png'  # ambient occlusion baked on this model's UVs


def body_material(obj):
    """The material that carries the body texture (the one with an image node)."""
    for m in obj.data.materials:
        if m and m.use_nodes and any(n.type == 'TEX_IMAGE' for n in m.node_tree.nodes):
            return m.name
    raise RuntimeError('No textured material on ' + obj.name)


def _bbox(obj):
    pts = [obj.matrix_world @ v.co for v in obj.data.vertices]
    a = np.array([p[:] for p in pts])
    return a.min(0), a.max(0)


def bake_outfit(glb, outfit_id):
    scene = bpy.context.scene
    rig = bpy.data.objects['PigeonRig']
    body = bpy.data.objects['Pigeon']
    rig.data.pose_position = 'REST'

    # 1. Import the retexture.
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=glb)
    new = [o for o in bpy.data.objects if o not in before]
    src_meshes = [o for o in new if o.type == 'MESH' and len(o.data.vertices) > 100]
    if not src_meshes:
        for o in new:
            bpy.data.objects.remove(o, do_unlink=True)
        raise RuntimeError('No mesh in ' + glb)
    src = max(src_meshes, key=lambda o: len(o.data.vertices))  # the pigeon, not importer helpers
    world = src.matrix_world.copy()
    src.parent = None
    src.matrix_world = world
    src.modifiers.clear()  # Tripo's own rig: we only want the rest shape
    for o in new:
        if o is not src:
            bpy.data.objects.remove(o, do_unlink=True)
    if src.name not in bpy.context.view_layer.objects:
        scene.collection.objects.link(src)

    # 2. A copy of our body with only the suit/feather faces (not the eyes or the feather wings).
    target = body.copy()
    target.data = body.data.copy()
    target.modifiers.clear()
    target.parent = None
    target.matrix_world = body.matrix_world
    scene.collection.objects.link(target)
    body_mat = body_material(body)
    keep = [i for i, m in enumerate(target.data.materials) if m and m.name == body_mat]
    bm = bmesh.new()
    bm.from_mesh(target.data)
    bmesh.ops.delete(bm, geom=[f for f in bm.faces if f.material_index not in keep], context='FACES')
    bm.to_mesh(target.data)
    bm.free()

    # 3. Line the retexture up with our body by its bounding box (same shape, maybe another scale/offset).
    tmin, tmax = _bbox(target)
    smin, smax = _bbox(src)
    k = float(np.mean((tmax - tmin) / np.maximum(smax - smin, 1e-6)))
    src.scale = [s * k for s in src.scale]
    bpy.context.view_layer.update()
    smin, smax = _bbox(src)
    src.location = src.location + Vector(((tmin + tmax) / 2 - (smin + smax) / 2).tolist())
    bpy.context.view_layer.update()

    # 4. Bake the retexture's colour onto our UVs.
    img = bpy.data.images.new('outfit_' + outfit_id, SIZE, SIZE)
    mat = bpy.data.materials.new('bake_target')
    mat.use_nodes = True
    node = mat.node_tree.nodes.new('ShaderNodeTexImage')
    node.image = img
    mat.node_tree.nodes.active = node
    target.data.materials.clear()
    target.data.materials.append(mat)

    old_engine = scene.render.engine
    scene.render.engine = 'CYCLES'
    scene.cycles.samples = 4
    scene.render.bake.use_pass_direct = False
    scene.render.bake.use_pass_indirect = False
    scene.render.bake.use_pass_color = True
    scene.render.bake.use_selected_to_active = True
    scene.render.bake.cage_extrusion = 0.02
    scene.render.bake.max_ray_distance = 0.06
    scene.render.bake.margin = 16
    bpy.ops.object.select_all(action='DESELECT')
    src.select_set(True)
    target.select_set(True)
    bpy.context.view_layer.objects.active = target
    bpy.ops.object.bake(type='DIFFUSE')
    scene.render.engine = old_engine

    # 5. Multiply in the ambient occlusion, exactly like the tux texture.
    px = np.empty(SIZE * SIZE * 4, dtype=np.float32)
    img.pixels.foreach_get(px)
    px = px.reshape(-1, 4)
    ao_img = bpy.data.images.get('tpose_ao') or bpy.data.images.load(os.path.join(ROOT, AO_FILE))
    ao = np.empty(len(ao_img.pixels), dtype=np.float32)
    ao_img.pixels.foreach_get(ao)
    ao = ao.reshape(-1, 4)[:, 0]
    if ao.size == px.shape[0]:
        shade = 0.42 + 0.58 * np.power(np.clip(ao, 0, 1), 1.2)
        px[:, :3] *= shade[:, None]
    px[:, 3] = 1
    img.pixels.foreach_set(px.ravel())

    # 6. Save next to the blend and into the website.
    settings = scene.render.image_settings
    old = (settings.file_format, settings.quality)
    settings.file_format, settings.quality = 'JPEG', 88
    out = []
    for folder in (os.path.join(ROOT, 'outfits'), WEB_OUT):
        os.makedirs(folder, exist_ok=True)
        path = os.path.normpath(os.path.join(folder, outfit_id + '.jpg'))
        img.save_render(path, scene=scene)
        out.append(path)
    settings.file_format, settings.quality = old

    # 7. Clean up: nothing in the blend changes.
    for o in (src, target):
        bpy.data.objects.remove(o, do_unlink=True)
    bpy.data.materials.remove(mat)
    rig.data.pose_position = 'POSE'
    return out


if 'OUTFIT_GLB' in globals():
    result = {'written': bake_outfit(OUTFIT_GLB, OUTFIT_ID)}
