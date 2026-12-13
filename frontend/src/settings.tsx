import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react'

// Viewing preferences that live in the Settings button (bottom right): concierge view, colour scheme, text size.
// Kept in localStorage so they survive reloads; applied as attributes on <html> that the stylesheet reads.

export type Theme = 'light' | 'dark' | 'auto'
export type TextSize = 0 | 1 | 2
export type Settings = { chatMode: boolean; theme: Theme; textSize: TextSize; reduceMotion: boolean; devMode: boolean; showSources: boolean }

const KEY = 'bilt-concierge-settings'
const osReduces = () => window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false
const DEFAULTS: Settings = { chatMode: false, theme: 'light', textSize: 0, reduceMotion: false, devMode: false, showSources: false }

function load(): Settings {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) ?? '{}') as Partial<Settings>
    return {
      chatMode: raw.chatMode === true,
      theme: raw.theme === 'dark' || raw.theme === 'auto' ? raw.theme : 'light',
      textSize: raw.textSize === 1 || raw.textSize === 2 ? raw.textSize : 0,
      reduceMotion: typeof raw.reduceMotion === 'boolean' ? raw.reduceMotion : osReduces(),
      devMode: raw.devMode === true,
      showSources: raw.showSources === true,
    }
  } catch {
    return DEFAULTS
  }
}

type Ctx = { settings: Settings; update: (patch: Partial<Settings>) => void }
const SettingsCtx = createContext<Ctx | null>(null)

export function SettingsProvider({ children }: { children: ReactNode }) {
  const [settings, setSettings] = useState<Settings>(load)
  const [systemDark, setSystemDark] = useState(() => window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? false)

  useEffect(() => {
    const mq = window.matchMedia?.('(prefers-color-scheme: dark)')
    if (!mq) return
    const on = (e: MediaQueryListEvent) => setSystemDark(e.matches)
    mq.addEventListener('change', on)
    return () => mq.removeEventListener('change', on)
  }, [])

  useEffect(() => {
    const dark = settings.theme === 'dark' || (settings.theme === 'auto' && systemDark)
    document.documentElement.dataset.theme = dark ? 'dark' : 'light'
    document.documentElement.dataset.text = String(settings.textSize)
    document.documentElement.dataset.motion = settings.reduceMotion ? 'reduced' : 'full'
    // Simulated-data labels (.sim-label) show only when the presenter turns data sources on.
    document.documentElement.dataset.sources = settings.showSources ? 'shown' : 'hidden'
    window.dispatchEvent(new Event('bilt-motion'))
    try { localStorage.setItem(KEY, JSON.stringify(settings)) } catch { /* storage unavailable */ }
  }, [settings, systemDark])

  const update = useCallback((patch: Partial<Settings>) => setSettings((s) => ({ ...s, ...patch })), [])
  const value = useMemo(() => ({ settings, update }), [settings, update])
  return <SettingsCtx.Provider value={value}>{children}</SettingsCtx.Provider>
}

export function useSettings(): Ctx {
  const ctx = useContext(SettingsCtx)
  if (!ctx) throw new Error('useSettings outside SettingsProvider')
  return ctx
}
