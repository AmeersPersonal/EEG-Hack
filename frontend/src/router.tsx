import { useEffect, useState, type AnchorHTMLAttributes } from 'react'

// Tiny hash router: #/chat, #/checkout … Works with Vite dev and any static host, no extra package.
export type Route = '/' | '/chat' | '/gameday' | '/explore' | '/customize' | '/trips' | '/cart' | '/checkout' | '/account'

const ROUTES: Route[] = ['/', '/chat', '/gameday', '/explore', '/customize', '/trips', '/cart', '/checkout', '/account']

function current(): Route {
  const path = window.location.hash.replace(/^#/, '').split('?')[0] || '/'
  return (ROUTES as string[]).includes(path) ? (path as Route) : '/'
}

export function useRoute(): Route {
  const [route, setRoute] = useState<Route>(current)
  useEffect(() => {
    const onChange = () => {
      setRoute(current())
      window.scrollTo(0, 0)
    }
    window.addEventListener('hashchange', onChange)
    return () => window.removeEventListener('hashchange', onChange)
  }, [])
  return route
}

export function navigate(to: Route) {
  window.location.hash = to
}

export function Link({ to, ...rest }: { to: Route } & AnchorHTMLAttributes<HTMLAnchorElement>) {
  return <a href={`#${to}`} {...rest} />
}
