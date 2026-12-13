import { useEffect, useState } from 'react'

/** Tracks a CSS media query, so layout choices that live in props (like the pigeon's size) can follow it. */
export function useMedia(query: string): boolean {
  const [matches, setMatches] = useState(() => window.matchMedia(query).matches)
  useEffect(() => {
    const mq = window.matchMedia(query)
    const on = () => setMatches(mq.matches)
    mq.addEventListener('change', on)
    on()
    return () => mq.removeEventListener('change', on)
  }, [query])
  return matches
}

export const PHONE = '(max-width: 820px)'

/** Window height, so a desktop pigeon can be sized to fit and is never taller than the space he stands in. */
export function useViewportHeight(): number {
  const [h, setH] = useState(() => window.innerHeight)
  useEffect(() => {
    const on = () => setH(window.innerHeight)
    window.addEventListener('resize', on)
    return () => window.removeEventListener('resize', on)
  }, [])
  return h
}

/** Desktop: the whole bird always fits. `chrome` is the room the page needs around him (header, bubble, padding). */
export const fitBird = (max: number, height: number, chrome: number) => Math.max(240, Math.min(max, height - chrome))
