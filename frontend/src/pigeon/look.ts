// The member's pigeon: its name and skin. Kept in this browser only.
// Skins are texture swaps on the same model and rig (pigeon/bake_skin_pack.py bakes them). They are free:
// the member's tier (from their points, see tiers.ts) decides which ones are unlocked.

import type { TierId } from './tiers'

export type Skin = { id: string; name: string; tier: TierId; swatch: string }

export const SKINS: Skin[] = [
  { id: 'tux', name: 'Tuxedo', tier: 'blue', swatch: '#302c32' },
  { id: 'ivory', name: 'Ivory', tier: 'blue', swatch: '#c4beae' },
  { id: 'navy', name: 'Navy', tier: 'blue', swatch: '#1f2e63' },
  { id: 'burgundy', name: 'Burgundy', tier: 'silver', swatch: '#731932' },
  { id: 'emerald', name: 'Emerald', tier: 'silver', swatch: '#1d6044' },
  { id: 'pinstripe', name: 'Pinstripe', tier: 'silver', swatch: '#3b3d46' },
  { id: 'denim', name: 'Denim', tier: 'gold', swatch: '#315985' },
  { id: 'camouflage', name: 'Camouflage', tier: 'gold', swatch: '#60663a' },
  { id: 'varsity', name: 'Varsity', tier: 'gold', swatch: '#5562a1' },
  { id: 'gold', name: 'Gold lame', tier: 'platinum', swatch: '#ae7e25' },
  { id: 'cyberpunk', name: 'Cyberpunk', tier: 'platinum', swatch: '#2d3343' },
  { id: 'eeghack', name: 'EEG Hack tee', tier: 'blue', swatch: '#e8702a' },
]

export type Look = { name: string; outfit: string }
export const DEFAULT_LOOK: Look = { name: 'Coo', outfit: 'tux' }
const KEY = 'bilt-concierge-pigeon'

export const skinUrl = (id: string) => `/outfits/${id}.jpg`
export const skinById = (id: string) => SKINS.find((s) => s.id === id)

export function loadLook(): Look {
  try {
    const raw = localStorage.getItem(KEY)
    const look = raw ? { ...DEFAULT_LOOK, ...(JSON.parse(raw) as Partial<Look>) } : DEFAULT_LOOK
    return skinById(look.outfit) ? look : { ...look, outfit: DEFAULT_LOOK.outfit } // a skin that no longer exists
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
