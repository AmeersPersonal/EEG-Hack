import { useEffect, useState } from 'react'
import * as api from '../api'
import { dollars, useStore } from '../store'
import type { Accounts, Gap } from '../types'

export default function Account() {
  const { online, signedIn, refreshAuth, signIn, signInError } = useStore()
  const [accounts, setAccounts] = useState<Accounts | null>(null)
  const [gaps, setGaps] = useState<Gap[] | null>(null)

  useEffect(() => {
    if (!online) return
    api.rewards().then(setAccounts, () => setAccounts(null))
    api.gaps().then(setGaps, () => setGaps(null))
  }, [online])

  return (
    <div className="two">
      <section className="card">
        <h2>Bilt account</h2>
        {!online ? <p className="muted">Backend offline.</p> : signedIn ? (
          <>
            <p>Connected. The concierge can read your Bilt account (read-only).</p>
            <button className="ghost" onClick={() => api.logout().then(refreshAuth)}>Sign out</button>
          </>
        ) : (
          <>
            <p className="muted">Not connected. Sign in on Bilt's own page; we never see your password.</p>
            <button onClick={signIn}>Sign in with Bilt</button>
            <p className="muted small">Bilt opens in a new tab. Approve there, then come back: this page updates by itself.</p>
            {signInError && <p className="error small">{signInError}</p>}
          </>
        )}

        <h2 className="spaced">Points from this app</h2>
        {!accounts ? <p className="muted">{online ? 'Loading…' : 'Backend offline.'}</p> : (
          <dl className="meta">
            {Object.entries(accounts).map(([p, a]) => (
              <div key={p}><dt>{p}</dt><dd>{a!.points.toLocaleString()} pts · {dollars(a!.paidCents)} paid</dd></div>
            ))}
          </dl>
        )}
        <p className="muted small">Counts completed checkouts since the backend started.</p>
      </section>

      <section className="card">
        <h2>What Bilt's APIs couldn't do yet</h2>
        <p className="muted small">Logged automatically by the backend: our product roadmap for the judges.</p>
        {!gaps ? <p className="muted">{online ? 'Loading…' : 'Backend offline.'}</p> : gaps.length === 0 ? <p className="muted">Nothing logged yet.</p> : (
          <ul className="list">
            {gaps.map((g) => (
              <li key={g.code}><div className="grow"><strong>{g.detail}</strong><span className="muted">{g.module} · seen {g.count}×</span></div></li>
            ))}
          </ul>
        )}
      </section>
    </div>
  )
}
