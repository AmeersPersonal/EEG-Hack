# Pigeon outfits

Every outfit is the **same model, same rig, same animations**: only the texture changes.
The website swaps `frontend/public/outfits/<id>.jpg` onto the pigeon (`src/pigeon/engine.ts` → `setOutfit`).
An outfit shows up in Account → Your concierge as soon as its file exists; until then it is greyed out.

## Making one (about 5 minutes each)

1. **Tripo:** open the T-pose pigeon (the model the site uses now) and use **Retexture** on it (texture only, keep the model). Paste the prompt from the table below. Download the result as **GLB**.
2. **Blender** (with `pigeon/pigeon_tpose.blend` open), in the Scripting tab or through the Blender MCP:
   ```python
   OUTFIT_GLB = '/Users/sabakarazanashvili/Downloads/<the tripo file>.glb'
   OUTFIT_ID = 'chef'   # the id from the table
   exec(open('/Users/sabakarazanashvili/Desktop/EEG-Hack/pigeon/bake_outfit.py').read())
   ```
   It bakes the new paint onto our rigged mesh's UVs (works even if Tripo changed its UV layout), adds the same ambient-occlusion shading the tux has, and writes `pigeon/outfits/<id>.jpg` and `frontend/public/outfits/<id>.jpg`. Takes ~7 s. The .blend is left unchanged.
3. Reload the site, pick it on Account.

Every prompt starts with the same base so the pigeon stays the same character:

> **Base:** *Stylized low-poly pigeon, same character: dark black sunglasses, grey head feathers with a teal and purple iridescent neck, orange beak and orange feet, grey wings and tail. Clean flat colours, soft shading, no text, no logos, no brand marks.*

| id | Name | Prompt (after the base) |
|---|---|---|
| `tux` | Tuxedo | *(already done: the original)* |
| `business_casual` | Business casual | Wearing a navy blazer over a light blue open-collar shirt, beige chinos. |
| `spy` | Spy | Wearing a belted tan trench coat with the collar up over a black turtleneck. |
| `basketball` | Basketball | Wearing a plain sleeveless basketball jersey and shorts in red and white, number 7, no team name. |
| `football` | Football | Wearing a plain football jersey in green and white with shoulder pads, number 12, no team name. |
| `soccer` | Soccer | Wearing a plain blue soccer kit with a white collar and white shorts, number 10. |
| `tennis` | Tennis | Wearing a white tennis polo and white shorts with a green sweatband. |
| `golf` | Golf | Wearing a pastel argyle sweater vest over a white polo, checked trousers. |
| `chef` | Chef | Wearing a white double-breasted chef jacket with black buttons and a white apron. |
| `hoodie` | Hoodie | Wearing an oversized heather grey hoodie and black joggers, streetwear. |
| `varsity` | Varsity jacket | Wearing a maroon varsity jacket with cream leather sleeves, plain chest, no letters. |
| `denim` | Denim | Wearing a light-wash denim jacket over a white t-shirt and dark jeans. |
| `biker` | Biker leather | Wearing a black leather biker jacket with silver zips over a white t-shirt. |
| `hawaiian` | Hawaiian shirt | Wearing a bright short-sleeve Hawaiian shirt with hibiscus flowers and khaki shorts. |
| `ski` | Ski | Wearing a puffy orange ski jacket and dark ski pants. |
| `pilot` | Pilot | Wearing a white pilot shirt with gold epaulettes and a black tie, dark trousers. |
| `astronaut` | Astronaut | Wearing a white astronaut suit with grey panels and an orange chest stripe, no flags. |
| `rockstar` | Rockstar | Wearing a black studded leather vest over a ripped band-less black t-shirt, chains. |
| `cozy_sweater` | Cozy sweater | Wearing a chunky cream cable-knit sweater and brown corduroy trousers. |
| `royal` | Royal | Wearing a deep red velvet robe with white fur trim and gold buttons. |

Notes
- The shades are part of the model, so every outfit keeps them (good: it's his thing).
- The two little limbs on his back were deleted from our copy; if a retexture paints them, that paint is simply ignored.
- If a bake looks smeared somewhere, the retexture's shape drifted from the original; re-run Tripo's retexture rather than regenerating the model.
- Real team colours are fine; real team names and logos are not.

## Hats (later)

Hats change the shape, so they can't be a texture. Plan: each hat is its own small model (Tripo or modelled) parented to the `head` bone in Blender and exported as `frontend/public/hats/<id>.glb`; the engine attaches it to the head bone at runtime, so it follows every animation. Hats are picked separately from outfits.
