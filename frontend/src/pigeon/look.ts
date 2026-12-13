// The member's pigeon: its name and outfit. Kept in this browser only.
// Outfits are texture swaps on the same model and rig (pigeon/bake_outfit.py makes them from Tripo retextures).

export type Outfit = { id: string; name: string }

/** All 20 outfits. One is live until its texture exists at /outfits/<id>.jpg (see pigeon/OUTFITS.md). */
export const OUTFITS: Outfit[] = [
  { id: 'tux', name: 'Tuxedo' },
  { id: 'business_casual', name: 'Business casual' },
  { id: 'spy', name: 'Spy' },
  { id: 'basketball', name: 'Basketball' },
  { id: 'football', name: 'Football' },
  { id: 'soccer', name: 'Soccer' },
  { id: 'tennis', name: 'Tennis' },
  { id: 'golf', name: 'Golf' },
  { id: 'chef', name: 'Chef' },
  { id: 'hoodie', name: 'Hoodie' },
  { id: 'varsity', name: 'Varsity jacket' },
  { id: 'denim', name: 'Denim' },
  { id: 'biker', name: 'Biker leather' },
  { id: 'hawaiian', name: 'Hawaiian shirt' },
  { id: 'ski', name: 'Ski' },
  { id: 'pilot', name: 'Pilot' },
  { id: 'astronaut', name: 'Astronaut' },
  { id: 'rockstar', name: 'Rockstar' },
  { id: 'cozy_sweater', name: 'Cozy sweater' },
  { id: 'royal', name: 'Royal' },
]

export type Look = { name: string; outfit: string }
export const DEFAULT_LOOK: Look = { name: 'Coo', outfit: 'tux' }
const KEY = 'bilt-concierge-pigeon'

export const outfitUrl = (id: string) => `/outfits/${id}.jpg`

export function loadLook(): Look {
  try {
    const raw = localStorage.getItem(KEY)
    return raw ? { ...DEFAULT_LOOK, ...(JSON.parse(raw) as Partial<Look>) } : DEFAULT_LOOK
  } catch {
    return DEFAULT_LOOK
  }
}

export function saveLook(look: Look) {
  try {
    localStorage.setItem(KEY, JSON.stringify(look))
  } catch {
    // storage unavailable: the look lasts until the page closes
  }
}

/** Which outfit textures exist yet (the dev server answers missing files with the page, so check the type). */
export async function readyOutfits(): Promise<Set<string>> {
  const found = await Promise.all(
    OUTFITS.map(async (o) => {
      try {
        const r = await fetch(outfitUrl(o.id), { method: 'HEAD' })
        return r.ok && (r.headers.get('content-type') ?? '').startsWith('image/') ? o.id : null
      } catch {
        return null
      }
    }),
  )
  return new Set(found.filter((x): x is string => x != null))
}
