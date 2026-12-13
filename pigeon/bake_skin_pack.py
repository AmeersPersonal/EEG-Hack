"""Turn the Tripo skin pack (10 recoloured base-colour atlases on the model's own UVs) into web skins.

    python3 bake_skin_pack.py ~/Downloads/pigeon_outfit_texture_pack

For each pack texture this multiplies in the baked ambient occlusion (the same shade the tux uses:
0.42 + 0.58 * ao^1.2), writes frontend/public/outfits/<id>.jpg (and a copy in pigeon/outfits/), and prints the
average garment colour (from clothing_mask.png) to use as the skin's swatch in frontend/src/pigeon/look.ts.
Needs only Pillow and numpy; no Blender.
"""
import sys, os
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
PACK = os.path.expanduser(sys.argv[1] if len(sys.argv) > 1 else '~/Downloads/pigeon_outfit_texture_pack')
OUT_WEB = os.path.join(HERE, '..', 'frontend', 'public', 'outfits')
OUT_SRC = os.path.join(HERE, 'outfits')
# pack file -> skin id (00_original is the tuxedo we already ship)
SKINS = {'00_original': 'tux', '01_ivory': 'ivory', '02_navy': 'navy', '03_burgundy': 'burgundy', '04_emerald': 'emerald',
         '05_pinstripe': 'pinstripe', '06_denim': 'denim', '07_camouflage': 'camouflage', '08_varsity': 'varsity',
         '09_gold': 'gold', '10_cyberpunk': 'cyberpunk'}

ao = np.asarray(Image.open(os.path.join(HERE, 'pigeon_tpose_ao.png')).convert('L').resize((2048, 2048)), dtype=np.float32) / 255
shade = (0.42 + 0.58 * np.power(np.clip(ao, 0, 1), 1.2))[..., None]
mask = np.asarray(Image.open(os.path.join(PACK, 'clothing_mask.png')).convert('L').resize((2048, 2048))) > 128
os.makedirs(OUT_WEB, exist_ok=True)
os.makedirs(OUT_SRC, exist_ok=True)

for name, skin in SKINS.items():
    img = np.asarray(Image.open(os.path.join(PACK, name + '.png')).convert('RGB'), dtype=np.float32) / 255
    mean = (img[mask].mean(axis=0) * 255).round().astype(int) if mask.any() else (img.reshape(-1, 3).mean(axis=0) * 255).astype(int)
    out = Image.fromarray((np.clip(img * shade, 0, 1) * 255 + 0.5).astype(np.uint8))
    for d in (OUT_WEB, OUT_SRC):
        out.save(os.path.join(d, skin + '.jpg'), quality=86, optimize=True)
    print(f"{skin:11s} swatch #{mean[0]:02x}{mean[1]:02x}{mean[2]:02x}")
