import { Link, useRoute, type Route } from './router'
import { StoreProvider, useStore } from './store'
import Main from './pages/Main'
import GameDay from './pages/GameDay'
import Chat from './pages/Chat'
import Customize from './pages/Customize'
import Explore from './pages/Explore'
import Trips from './pages/Trips'
import Cart from './pages/Cart'
import Checkout from './pages/Checkout'
import Account from './pages/Account'
import Activity from './pages/Activity'
import { lazy, Suspense } from 'react'

const PigeonStage = lazy(() => import('./pigeon/PigeonStage'))

const PAGES: Record<Route, () => React.JSX.Element> = {
  '/': Main,
  '/chat': Chat,
  '/gameday': GameDay,
  '/explore': Explore,
  '/customize': Customize,
  '/trips': Trips,
  '/cart': Cart,
  '/checkout': Checkout,
  '/account': Account,
}

// Pages without their own big perch (home and Customize have one) get a small one under the top bar,
// so the pigeon always has a spot on the page instead of parking in the corner.
const SAYS: Partial<Record<Route, string>> = {
  '/chat': 'Ask me anything.',
  '/gameday': "Let's plan the night.",
  '/explore': "Here's what's on.",
  '/trips': 'Where to?',
  '/cart': 'Your picks.',
  '/checkout': 'Almost there.',
  '/account': 'Your account.',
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
  const { online, cart, activityOpen, setActivityOpen, wornSkin, tryOn } = useStore()
  const Page = PAGES[route]
  return (
    <div className="app">
      <header className="top">
        <Link to="/" className="brand">BILT <span>Concierge</span></Link>
        <nav className="status" aria-label="Main">
          <span className={`dot ${online ? 'ok' : online === false ? 'off' : ''}`} title={online ? 'Backend connected' : 'Backend offline'} />
          <button type="button" className={`pillbtn ${activityOpen ? 'active' : ''}`} aria-expanded={activityOpen}
            onClick={() => setActivityOpen(!activityOpen)}>Activity</button>
          <Link to="/chat" className={`navicon ${route === '/chat' ? 'active' : ''}`}>Chat</Link>
          <Link to="/gameday" className={`navicon ${route === '/gameday' ? 'active' : ''}`}>Game day</Link>
          <Link to="/explore" className={`navicon ${route === '/explore' || route === '/trips' ? 'active' : ''}`}>Explore</Link>
          <Link to="/cart" id="cart-link" className={`navicon ${route === '/cart' || route === '/checkout' ? 'active' : ''}`}>
            Cart{cart.length > 0 && <span className="badge">{cart.length}</span>}
          </Link>
          <Link to="/account" className={`navicon ${route === '/account' ? 'active' : ''}`}>Account</Link>
        </nav>
      </header>
      {online === false && (
        <p className="banner">Backend offline. Start it with <code>npm run dev</code> in <code>frontend/</code>.</p>
      )}
      {SAYS[route] && (
        <div className="page-perch">
          <div className="perch-box" aria-hidden="true"><div id="pigeon-perch" data-size="104" /></div>
          <p className="perch-say">{SAYS[route]}</p>
        </div>
      )}
      <main>
        <Page />
      </main>
      <Activity />
      <Suspense fallback={null}><PigeonStage outfit={tryOn ?? wornSkin} /></Suspense>
    </div>
  )
}
