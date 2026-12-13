import { lazy, Suspense, useEffect } from 'react'
import { Link, useRoute, type Route } from './router'
import { StoreProvider, useStore } from './store'
import { SettingsProvider, useSettings } from './settings'
import { Icon, type IconName } from './Icons'
import Perch from './Perch'
import SettingsMenu from './SettingsMenu'
import { PHONE, fitBird, useMedia, useViewportHeight } from './useMedia'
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

const PigeonStage = lazy(() => import('./pigeon/PigeonStage'))

/** Home is the guided stage, or the plain chat thread when the member chose that in Settings. */
function Home() {
  const { settings } = useSettings()
  return settings.chatMode ? <Chat /> : <Main />
}

const PAGES: Record<Route, () => React.JSX.Element> = {
  '/': Home,
  '/gameday': GameDay,
  '/explore': Explore,
  '/customize': Customize,
  '/trips': Trips,
  '/cart': Cart,
  '/checkout': Checkout,
  '/account': Account,
}

const NAV: { to: Route; label: string; icon: IconName; also?: Route[] }[] = [
  { to: '/', label: 'Concierge', icon: 'bell' },
  { to: '/gameday', label: 'Game day', icon: 'ticket' },
  { to: '/explore', label: 'Explore', icon: 'compass', also: ['/trips'] },
  { to: '/cart', label: 'Cart', icon: 'bag', also: ['/checkout'] },
  { to: '/account', label: 'Account', icon: 'user', also: ['/customize'] },
]

// Every page keeps the same feel as the home stage: the pigeon big on the left with one line to say,
// the page's content beside him. (The guided home and Customize have their own stage.)
const SAYS: Partial<Record<Route, string>> = {
  '/gameday': "Pick a game and I'll plan the night around it.",
  '/explore': "Here's what's on. Tap anything and I'll plan it.",
  '/trips': "Where to? I'll find flights and plan around the event.",
  '/cart': 'Your picks. Nothing is charged until checkout.',
  '/checkout': 'Almost there. Check it over, then pay.',
  '/account': 'Your account, your points, your look.',
}

export default function App() {
  return (
    <SettingsProvider>
      <StoreProvider>
        <Shell />
      </StoreProvider>
    </SettingsProvider>
  )
}

function Shell() {
  const route = useRoute()
  const { settings } = useSettings()
  const { online, cart, activityOpen, setActivityOpen, wornSkin, tryOn } = useStore()
  const Page = PAGES[route]
  const phone = useMedia(PHONE)
  const vh = useViewportHeight()
  // A new page starts with the drawer closed and keyboard focus at the top of the content.
  useEffect(() => {
    setActivityOpen(false)
    document.querySelector<HTMLElement>('main')?.focus({ preventScroll: true })
  }, [route, setActivityOpen])
  const says = route === '/' ? (settings.chatMode ? 'Ask me anything.' : undefined) : SAYS[route]
  return (
    <div className="app">
      <header className="top">
        <Link to="/" className="brand">BILT <span>Concierge</span></Link>
        <span className={`dot ${online ? 'ok' : online === false ? 'off' : ''}`} role="img" aria-label={online ? 'Backend connected' : online === false ? 'Backend offline' : 'Checking the backend'} title={online ? 'Backend connected' : online === false ? 'Backend offline' : 'Checking the backend…'} />
        <nav className="status" aria-label="Main">
          {NAV.map((n) => {
            const active = route === n.to || n.also?.includes(route)
            return (
              <Link key={n.to} to={n.to} aria-label={n.label} id={n.to === '/cart' ? 'cart-link' : undefined} className={`navitem ${active ? 'active' : ''}`} aria-current={active ? 'page' : undefined}>
                <Icon name={n.icon} />
                <span>{n.label}</span>
                {n.to === '/cart' && cart.length > 0 && <span className="badge">{cart.length}<span className="sr-only"> in cart</span></span>}
              </Link>
            )
          })}
          <span className="nav-sep" aria-hidden="true" />
          <button type="button" data-activity-trigger className={`navitem navbtn ${activityOpen ? 'active' : ''}`} aria-expanded={activityOpen} aria-controls="activity-drawer" aria-label="Activity"
            onClick={() => setActivityOpen(!activityOpen)}>
            <Icon name="clock" /><span>Activity</span>
          </button>
        </nav>
      </header>
      {online === false && (
        <p className="banner">Backend offline. Start it with <code>npm run dev</code> in <code>frontend/</code>.</p>
      )}
      {says ? (
        <main className={`with-stage ${route === '/explore' ? 'side-left' : ''}`} tabIndex={-1}>
          <aside className="side-pigeon" aria-label="Concierge">
            <div className="slot-plan pop" key={says}><div className="dialogue"><div className="say"><p>{says}</p></div></div></div>
            <Perch size={phone ? 210 : route === '/explore' ? fitBird(470, vh, 280) : fitBird(400, vh, 300)} peek={phone ? 0.5 : 0} tuck={phone} />
          </aside>
          <div className="side-content"><Page /></div>
        </main>
      ) : (
        <main tabIndex={-1}><Page /></main>
      )}
      <Activity />
      <SettingsMenu />
      <Suspense fallback={null}><PigeonStage outfit={tryOn ?? wornSkin} /></Suspense>
    </div>
  )
}
