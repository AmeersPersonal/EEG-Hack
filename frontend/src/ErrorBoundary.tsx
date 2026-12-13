import { Component, type ErrorInfo, type ReactNode } from 'react'

// If any page throws while rendering, React would unmount the whole app and leave a blank white screen.
// This keeps a way back on screen instead, and logs the cause to the console.
export default class ErrorBoundary extends Component<{ children: ReactNode }, { error: Error | null }> {
  state = { error: null as Error | null }
  static getDerivedStateFromError(error: Error) { return { error } }
  componentDidCatch(error: Error, info: ErrorInfo) { console.error('Concierge crashed while rendering:', error, info.componentStack) }
  render() {
    if (!this.state.error) return this.props.children
    return (
      <div role="alert" style={{ minHeight: '100vh', display: 'grid', placeItems: 'center', padding: 24, background: 'var(--bg, #fff)', color: 'var(--ink, #111)', font: '16px/1.5 system-ui, sans-serif' }}>
        <div style={{ maxWidth: 420, textAlign: 'center', display: 'grid', gap: 14 }}>
          <h1 style={{ margin: 0, fontSize: '1.4rem' }}>Something went wrong</h1>
          <p style={{ margin: 0, opacity: .75 }}>The page hit an error and stopped. Your cart is safe. Reloading usually fixes it.</p>
          <p style={{ margin: 0, fontSize: '.8rem', opacity: .55, overflowWrap: 'anywhere' }}>{this.state.error.message}</p>
          <div style={{ display: 'flex', gap: 10, justifyContent: 'center' }}>
            <button type="button" onClick={() => window.location.reload()}>Reload</button>
            <button type="button" className="ghost" onClick={() => { try { sessionStorage.clear() } catch { /* ignore */ } window.location.hash = '#/'; window.location.reload() }}>Start over</button>
          </div>
        </div>
      </div>
    )
  }
}
