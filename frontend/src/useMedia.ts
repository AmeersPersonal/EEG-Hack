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
