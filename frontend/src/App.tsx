import { Link, useRoute, type Route } from './router'
import { StoreProvider, useStore } from './store'
import * as api from './api'
import Home from './pages/Home'
import Concierge from './pages/Concierge'
import Events from './pages/Events'
import ForYou from './pages/ForYou'
import Cart from './pages/Cart'
import Checkout from './pages/Checkout'
import Account from './pages/Account'

const NAV: { to: Route; label: string }[] = [
  { to: '/', label: 'Home' },
  { to: '/concierge', label: 'Concierge' },
  { to: '/events', label: 'Events' },
  { to: '/for-you', label: 'For you' },
]

const PAGES: Record<Route, () => React.JSX.Element> = {
  '/': Home,
  '/concierge': Concierge,
  '/events': Events,
  '/for-you': ForYou,
  '/cart': Cart,
  '/checkout': Checkout,
  '/account': Account,
}

export default function App() {
  return (
    <StoreProvider>
      <Shell />
    </StoreProvider>
  )
}

function Shell() {
  const route = useRoute()
  const { online, signedIn, cart } = useStore()
  const Page = PAGES[route]
  return (
    <div className="app">
      <header className="top">
        <Link to="/" className="brand">Bilt <span>Concierge</span></Link>
        <nav aria-label="Main">
          {NAV.map((n) => (
            <Link key={n.to} to={n.to} className={route === n.to ? 'active' : ''} aria-current={route === n.to ? 'page' : undefined}>
              {n.label}
            </Link>
          ))}
        </nav>
        <div className="status">
          <span className={`dot ${online ? 'ok' : online === false ? 'off' : ''}`} title={online ? 'Backend connected' : 'Backend offline: sample data'} />
          {online && !signedIn && <a className="button ghost small-btn" href={api.loginUrl}>Sign in with Bilt</a>}
          <Link to="/account" className={`navicon ${route === '/account' ? 'active' : ''}`}>Account</Link>
          <Link to="/cart" className={`cartlink ${route === '/cart' || route === '/checkout' ? 'active' : ''}`}>
            Cart{cart.length > 0 && <span className="badge">{cart.length}</span>}
          </Link>
        </div>
      </header>
      {online === false && (
        <p className="banner">Backend offline: you're seeing sample data. Start it with <code>npm run dev</code> in <code>frontend/</code>.</p>
      )}
      <main>
        <Page />
      </main>
      <footer className="foot muted">Hackathon prototype · events and products are simulated sample data</footer>
    </div>
  )
}
