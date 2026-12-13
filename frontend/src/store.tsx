import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import * as api from './api'
import { pigeonBus } from './pigeon/bus'
import { loadLook, saveLook, skinById, type Look } from './pigeon/look'
import { ageDays, isUnlocked, tierFor, type Tier, type TierId, TIERS } from './pigeon/tiers'
import { useSettings } from './settings'
import { describe, payable, readable, type Entry, type Offer, type Turn, type TurnInput } from './turns'
import type { CartItem } from './types'

// App-wide state: backend status, Bilt sign-in, cart, and the ONE concierge conversation that the
// main page shows turn by turn and Chat mode shows as bubbles.

type Store = {
  online: boolean | null
  signedIn: boolean | null
  refreshAuth: () => void
  signIn: () => Promise<void>
  presenter: boolean
  signInError: string | null
  cart: CartItem[]
  addItem: (item: CartItem) => void
  remove: (id: string) => void
  /** the LAVA fan linked to the member (demo member when signed out); null while loading or when unlinked */
  fanId: string | null
  refreshFan: () => void
  clearCart: () => void
  // conversation
  entries: Entry[]
  current: Turn | null
  busy: boolean
  delivering: boolean
  turnCount: number
  send: (input: TurnInput) => Promise<void>
  addOffer: (offer: Offer) => Promise<void>
  skipOffer: (offer: Offer) => Promise<void>
  restart: () => void
  retry: () => void
  // the pigeon and the activity log
  look: Look
  setLook: (look: Look) => void
  /** the skin actually worn: the chosen one, or the tuxedo when the member's tier no longer unlocks it */
  wornSkin: string
  /** points that decide the tier: team points + points earned through this app */
  points: { team: number; app: number; total: number; loaded: boolean }
  tier: Tier
  /** account age in days (decides the tier) and the date it counts from */
  memberDays: number
  memberSince: string
  /** developer mode only */
  setMemberSince: (iso: string) => void
  /** demo only: pretend to be another tier to see what it unlocks (null = the real one) */
  previewTier: TierId | null
  /** a skin shown on the avatar without wearing it (to try a locked one); null = none */
  tryOn: string | null
  setTryOn: (id: string | null) => void
  setPreviewTier: (t: TierId | null) => void
  activityOpen: boolean
  setActivityOpen: (open: boolean) => void
}

const Ctx = createContext<Store | null>(null)
const CART_KEY = 'bilt-concierge-cart'
const TALK_KEY = 'bilt-concierge-talk'

function load<T>(storage: Storage, key: string, fallback: T): T {
  try {
    const raw = storage.getItem(key)
    return raw ? (JSON.parse(raw) as T) : fallback
  } catch {
    return fallback
  }
}
function save(storage: Storage, key: string, value: unknown) {
  try {
    storage.setItem(key, JSON.stringify(value))
  } catch {
    // storage unavailable (private mode): state just won't survive a refresh
  }
}

export function StoreProvider({ children }: { children: ReactNode }) {
  const [online, setOnline] = useState<boolean | null>(null)
  const [signedIn, setSignedIn] = useState<boolean | null>(null)
  const [signInError, setSignInError] = useState<string | null>(null)
  const [presenter, setPresenter] = useState(false)
  useEffect(() => {
    api.presenterMode().then(setPresenter)
  }, [])
  const [cart, setCart] = useState<CartItem[]>(() => load(localStorage, CART_KEY, []))
  const saved = load(sessionStorage, TALK_KEY, { conversationId: null as string | null, entries: [] as Entry[] })
  const [conversationId, setConversationId] = useState<string | null>(saved.conversationId)
  const [entries, setEntries] = useState<Entry[]>(saved.entries)
  const [busy, setBusy] = useState(false)
  const [delivering, setDelivering] = useState(false)
  const [look, setLookState] = useState<Look>(loadLook)
  const [activityOpen, setActivityOpen] = useState(false)
  const { settings } = useSettings()
  const [memberSince, setMemberSinceState] = useState<string>(() => {
    try {
      const saved = localStorage.getItem('bilt-concierge-since')
      if (saved && Number.isFinite(Date.parse(saved))) return saved
      const now = new Date().toISOString()
      localStorage.setItem('bilt-concierge-since', now)
      return now
    } catch { return new Date().toISOString() }
  })
  const setMemberSince = (iso: string) => {
    if (!Number.isFinite(Date.parse(iso))) return
    setMemberSinceState(iso)
    try { localStorage.setItem('bilt-concierge-since', iso) } catch { /* storage unavailable */ }
  }
  const [fanId, setFanId] = useState<string | null>(null)
  const [tryOn, setTryOn] = useState<string | null>(null)
  const [pts, setPts] = useState({ team: 0, app: 0, loaded: false })
  const [previewTier, setPreviewTierState] = useState<TierId | null>(() => {
    const v = sessionStorage.getItem('bilt-concierge-preview-tier')
    return TIERS.some((t) => t.id === v) ? (v as TierId) : null
  })
  const setPreviewTier = (t: TierId | null) => {
    setPreviewTierState(t)
    try { t ? sessionStorage.setItem('bilt-concierge-preview-tier', t) : sessionStorage.removeItem('bilt-concierge-preview-tier') } catch { /* storage unavailable */ }
  }
  const setLook = (l: Look) => {
    setLookState(l)
    saveLook(l)
  }
  const busyRef = useRef(false)
  const flying = useRef(false)
  const generation = useRef(0)
  const signInTimer = useRef<number | undefined>(undefined)

  const refreshAuth = () => {
    api.authStatus().then(setSignedIn)
  }

  // Sign-in finishes in Bilt's tab, so watch /auth/status for up to 3 minutes.
  async function signIn() {
    if (signInTimer.current !== undefined) return // already waiting for Bilt
    setSignInError(null)
    const problem = await api.login()
    if (problem) {
      setSignInError(problem)
      return
    }
    const until = Date.now() + 3 * 60_000
    signInTimer.current = window.setInterval(async () => {
      const now = await api.authStatus()
      if (now || Date.now() > until) {
        window.clearInterval(signInTimer.current)
        signInTimer.current = undefined
        setSignedIn(now)
      }
    }, 2000)
  }

  useEffect(() => {
    api.health().then(setOnline)
    refreshAuth()
    const timer = setInterval(() => { if (!document.hidden) void api.health().then(setOnline) }, 15000) // idle tabs stay quiet
    return () => { clearInterval(timer); window.clearInterval(signInTimer.current) }
  }, [])

  // The simulated LAVA profile that goes with the member: used by game day and dining earnings.
  // Points that decide the tier: team balance (when a team profile is linked) + points earned here.
  async function loadPoints(fan: string | null, isStale: () => boolean) {
    const [team, app] = await Promise.all([
      fan ? api.teamPoints(fan).then((t) => t.balance ?? 0, () => 0) : Promise.resolve(0),
      api.rewards().then((a) => Object.values(a).reduce((n, x) => n + (x?.points ?? 0), 0), () => 0),
    ])
    if (!isStale()) setPts({ team, app, loaded: true })
  }
  useEffect(() => {
    if (!online) return
    let stale = false
    void loadPoints(fanId, () => stale)
    return () => { stale = true }
  }, [online, fanId, cart.length])

  const refreshFan = () => { api.linkedFan(api.DEMO_MEMBER).then(setFanId, () => setFanId(null)) }
  useEffect(() => {
    if (online) refreshFan()
  }, [online])

  useEffect(() => save(localStorage, CART_KEY, cart), [cart])
  useEffect(() => save(sessionStorage, TALK_KEY, { conversationId, entries }), [conversationId, entries])

  const current = [...entries].reverse().find((e): e is Extract<Entry, { from: 'concierge' }> => e.from === 'concierge')?.turn ?? null
  const turnCount = entries.filter((e) => e.from === 'concierge').length

  async function send(input: TurnInput, again = false) {
    if (busyRef.current) return
    busyRef.current = true
    setBusy(true)
    const gen = generation.current
    const text = describe(input)
    if (again) setEntries((e) => (e[e.length - 1]?.from === 'error' ? e.slice(0, -1) : e))
    else if (text) setEntries((e) => [...e, { from: 'me', text, action: input.action ?? 'say', offerTitle: input.offerTitle }])
    try {
      let next: Turn
      try {
        next = await api.turn({ ...input, conversationId })
      } catch (e) {
        // The backend restarted or the member changed: start over with the same words.
        if (e instanceof api.BackendError && e.message.startsWith('Unknown conversation')) {
          next = await api.turn({ ...input, conversationId: null, message: input.message || text })
        } else throw e
      }
      if (gen !== generation.current) return // the member pressed New plan while this was in flight
      setConversationId(next.conversationId)
      setEntries((e) => [...e, { from: 'concierge', turn: next }])
      pigeonBus.poke()
    } catch (e) {
      const reason = e instanceof api.BackendError ? e.message : "Can't reach the concierge. Is the backend running?"
      const message = readable(reason)
      if (gen === generation.current) setEntries((list) => [...list, { from: 'error', text: message, input }])
    } finally {
      busyRef.current = false
      setBusy(false)
    }
  }

  async function addOffer(offer: Offer) {
    if (busyRef.current) return // the plan is still moving; a second tap must not add twice
    // The model reuses offer ids ("offer-1") across offers and chats, so identify the item by what it is.
    const id = JSON.stringify([offer.partner, offer.title, offer.when, offer.where, offer.priceCents])
    const item: CartItem = { id, name: offer.title, partner: offer.partner,
      ...(payable(offer.priceCents) ? { priceCents: offer.priceCents } : { priceCents: 0, priceMissing: true }) }
    // Added at once: an animation that is interrupted, paused or replaced must not lose the item.
    addItem(item)
    // The pigeon acts out the delivery, one at a time. Meanwhile ask for the next step.
    let delivery = Promise.resolve()
    if (!flying.current) {
      flying.current = true
      setDelivering(true)
      delivery = pigeonBus.deliver(() => {}).finally(() => {
        flying.current = false
        setDelivering(false)
      })
    }
    await Promise.all([delivery, send({ action: 'add', offerTitle: offer.title })])
  }

  const skipOffer = (offer: Offer) => send({ action: 'skip', offerTitle: offer.title })

  /** Re-send the last input after an error, without repeating the member's line. */
  function retry() {
    const entry = entries.at(-1)
    if (entry?.from !== 'error') return
    if (entry.input) {
      void send(entry.input, true)
    } else {
      // Older sessions did not save retry inputs. Only replay a first message,
      // where we know the text is not an answer or an offer action.
      const firstMessage = entries[0]
      if (entries.length === 2 && firstMessage?.from === 'me') {
        void send({ message: firstMessage.text }, true)
      }
    }
  }

  function restart() {
    generation.current += 1 // late replies to the old plan are ignored
    setConversationId(null)
    setEntries([])
  }

  const addItem = (item: CartItem) => setCart((c) => (c.some((x) => x.id === item.id) ? c : [...c, item]))
  const total = pts.team + pts.app
  const memberDays = ageDays(memberSince)
  const tier = settings.devMode && previewTier ? TIERS.find((t) => t.id === previewTier)! : tierFor(memberDays)
  const wornSkin = (() => {
    const skin = skinById(look.outfit)
    return skin && isUnlocked(skin.tier, tier.id) ? skin.id : 'tux'
  })()
  const remove = (id: string) => setCart((c) => c.filter((x) => x.id !== id))
  const clearCart = () => setCart([])

  return (
    <Ctx.Provider value={{ online, signedIn, refreshAuth, signIn, signInError, presenter, cart, addItem, remove, clearCart, fanId, refreshFan, entries, current, busy, delivering, turnCount, send: (i: TurnInput) => send(i), addOffer, skipOffer, restart, retry, look, setLook, wornSkin, points: { ...pts, total }, tier, memberDays, memberSince, setMemberSince, previewTier: settings.devMode ? previewTier : null, setPreviewTier, tryOn, setTryOn, activityOpen, setActivityOpen }}>
      {children}
    </Ctx.Provider>
  )
}

export function useStore(): Store {
  const store = useContext(Ctx)
  if (!store) throw new Error('useStore must be used inside StoreProvider')
  return store
}

export const dollars = (cents: number) =>
  `$${(cents / 100).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
