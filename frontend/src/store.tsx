import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import * as api from './api'
import { pigeonBus } from './pigeon/bus'
import { loadLook, saveLook, type Look } from './pigeon/look'
import { describe, payable, type Entry, type Offer, type Turn, type TurnInput } from './turns'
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
  const [fanId, setFanId] = useState<string | null>(null)
  const setLook = (l: Look) => {
    setLookState(l)
    saveLook(l)
  }
  const busyRef = useRef(false)
  const flying = useRef(false)

  const refreshAuth = () => {
    api.authStatus().then(setSignedIn)
  }

  // Sign-in finishes in Bilt's tab, so watch /auth/status for up to 3 minutes.
  async function signIn() {
    setSignInError(null)
    const problem = await api.login()
    if (problem) {
      setSignInError(problem)
      return
    }
    const until = Date.now() + 3 * 60_000
    const timer = setInterval(async () => {
      const now = await api.authStatus()
      if (now || Date.now() > until) {
        clearInterval(timer)
        setSignedIn(now)
      }
    }, 2000)
  }

  useEffect(() => {
    api.health().then(setOnline)
    refreshAuth()
    const timer = setInterval(() => api.health().then(setOnline), 15000)
    return () => clearInterval(timer)
  }, [])

  // The simulated LAVA profile that goes with the member: used by game day and dining earnings.
  const refreshFan = () => { api.linkedFan(api.DEMO_MEMBER).then(setFanId) }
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
    const text = describe(input)
    if (again) setEntries((e) => (e[e.length - 1]?.from === 'error' ? e.slice(0, -1) : e))
    else if (text) setEntries((e) => [...e, { from: 'me', text }])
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
      setConversationId(next.conversationId)
      setEntries((e) => [...e, { from: 'concierge', turn: next }])
      pigeonBus.poke()
    } catch (e) {
      const reason = e instanceof api.BackendError ? e.message : "Can't reach the concierge. Is the backend running?"
      const message = reason.includes('GEMINI_API_KEY')
        ? 'The concierge is temporarily unavailable. Try again in a moment.'
        : reason
      setEntries((list) => [...list, { from: 'error', text: message, input }])
    } finally {
      busyRef.current = false
      setBusy(false)
    }
  }

  async function addOffer(offer: Offer) {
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
    setConversationId(null)
    setEntries([])
  }

  const addItem = (item: CartItem) => setCart((c) => (c.some((x) => x.id === item.id) ? c : [...c, item]))
  const remove = (id: string) => setCart((c) => c.filter((x) => x.id !== id))
  const clearCart = () => setCart([])

  return (
    <Ctx.Provider value={{ online, signedIn, refreshAuth, signIn, signInError, presenter, cart, addItem, remove, clearCart, fanId, refreshFan, entries, current, busy, delivering, turnCount, send: (i: TurnInput) => send(i), addOffer, skipOffer, restart, retry, look, setLook, activityOpen, setActivityOpen }}>
      {children}
    </Ctx.Provider>
  )
}

export function useStore(): Store {
  const store = useContext(Ctx)
  if (!store) throw new Error('useStore must be used inside StoreProvider')
  return store
}

export const dollars = (cents: number) => `$${(cents / 100).toFixed(2)}`
