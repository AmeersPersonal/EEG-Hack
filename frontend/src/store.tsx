import { createContext, useContext, useEffect, useState, type ReactNode } from 'react'
import * as api from './api'
import type { CartItem } from './types'

// App-wide state: cart (kept in localStorage so a refresh doesn't empty it), chat, and backend status.

export type Msg = { from: 'me' | 'concierge' | 'error'; text: string }

type Store = {
  online: boolean | null
  signedIn: boolean | null
  refreshAuth: () => void
  signIn: () => Promise<void>
  signInError: string | null
  cart: CartItem[]
  inCart: (id: string) => boolean
  toggle: (item: CartItem) => void
  remove: (id: string) => void
  clearCart: () => void
  messages: Msg[]
  sending: boolean
  send: (text: string) => Promise<void>
}

const Ctx = createContext<Store | null>(null)
const CART_KEY = 'bilt-concierge-cart'
const GREETING: Msg = { from: 'concierge', text: 'Hi! Tell me what you are planning: a game, a trip, a night out.' }

function loadCart(): CartItem[] {
  try {
    const raw = localStorage.getItem(CART_KEY)
    return raw ? (JSON.parse(raw) as CartItem[]) : []
  } catch {
    return []
  }
}

export function StoreProvider({ children }: { children: ReactNode }) {
  const [online, setOnline] = useState<boolean | null>(null)
  const [signedIn, setSignedIn] = useState<boolean | null>(null)
  const [cart, setCart] = useState<CartItem[]>(loadCart)
  const [messages, setMessages] = useState<Msg[]>([GREETING])
  const [conversationId, setConversationId] = useState<string | null>(null)
  const [sending, setSending] = useState(false)
  const [signInError, setSignInError] = useState<string | null>(null)

  const refreshAuth = () => {
    api.authStatus().then(setSignedIn)
  }

  // Sign-in finishes in Bilt's tab, so watch /auth/status for up to 3 minutes.
  async function signIn() {
    setSignInError(null)
    if (!(await api.login())) {
      setSignInError("Couldn't start Bilt sign-in. Is the backend running?")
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

  useEffect(() => {
    try {
      localStorage.setItem(CART_KEY, JSON.stringify(cart))
    } catch {
      // storage unavailable (private mode): cart just won't survive a refresh
    }
  }, [cart])

  const inCart = (id: string) => cart.some((c) => c.id === id)
  const toggle = (item: CartItem) =>
    setCart((c) => (c.some((x) => x.id === item.id) ? c.filter((x) => x.id !== item.id) : [...c, item]))
  const remove = (id: string) => setCart((c) => c.filter((x) => x.id !== id))
  const clearCart = () => setCart([])

  async function send(text: string) {
    if (!text.trim() || sending) return
    setMessages((m) => [...m, { from: 'me', text }])
    setSending(true)
    let res = await api.chat(conversationId, text)
    if (res.error?.startsWith('Unknown conversation')) {
      // The backend restarted or the member changed; start a fresh conversation.
      res = await api.chat(null, text)
    }
    if (res.error) {
      setMessages((m) => [...m, { from: 'error', text: res.error! }])
    } else {
      if (res.live) setConversationId(res.data.conversationId)
      setMessages((m) => [...m, { from: 'concierge', text: res.data.reply }])
    }
    setSending(false)
  }

  return (
    <Ctx.Provider value={{ online, signedIn, refreshAuth, signIn, signInError, cart, inCart, toggle, remove, clearCart, messages, sending, send }}>
      {children}
    </Ctx.Provider>
  )
}

export function useStore(): Store {
  const store = useContext(Ctx)
  if (!store) throw new Error('useStore must be used inside StoreProvider')
  return store
}

// Demo prices until the catalog carries real ones (logged as a gap for Bilt).
export const EVENT_PRICE = 12000
export const PICK_PRICE = 3500
export const dollars = (cents: number) => `$${(cents / 100).toFixed(2)}`
