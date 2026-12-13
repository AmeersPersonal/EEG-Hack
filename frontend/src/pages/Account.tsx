import { useEffect, useState } from 'react'
import * as api from '../api'
import { Link } from '../router'
import { dollars, useStore } from '../store'
import { SKINS, skinById } from '../pigeon/look'
import { isUnlocked } from '../pigeon/tiers'
import type { Accounts, Gap, PartnerEarnings, TeamPoints } from '../types'

export default function Account() {
  const { online, signedIn, refreshAuth, signIn, signInError, fanId, refreshFan } = useStore()
  const [accounts, setAccounts] = useState<Accounts | null>(null)
  const [gaps, setGaps] = useState<Gap[] | null>(null)
  const [team, setTeam] = useState<TeamPoints | null>(null)
  const [earned, setEarned] = useState<PartnerEarnings | null>(null)

  const [loadFailed, setLoadFailed] = useState(false)
  useEffect(() => {
    if (!online) return
    let stale = false
    Promise.all([api.rewards(), api.gaps()]).then(([a, g]) => { if (!stale) { setAccounts(a); setGaps(g); setLoadFailed(false) } }, () => { if (!stale) setLoadFailed(true) })
    return () => { stale = true }
  }, [online])

  useEffect(() => {
    if (!online || !fanId) return
    let stale = false
    Promise.all([api.teamPoints(fanId), api.partnerEarnings(fanId)]).then(([t, e]) => { if (!stale) { setTeam(t); setEarned(e) } }, () => { if (!stale) { setTeam(null); setEarned(null) } })
    return () => { stale = true }
  }, [online, fanId])

  return (
    <div className="stack">
    <CustomizeCard />
    {online && <LavaCard key={fanId ?? 'none'} fanId={fanId} refreshFan={refreshFan} />}
    <div className="two">
      <section className="card">
        <h2>Bilt account</h2>
        {online === null ? <p className="muted">Checking…</p> : !online ? <p className="muted">Backend offline. It will reconnect on its own.</p> : signedIn ? (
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

        {team && (
          <>
            <h2 className="spaced">Team points <small className="tag">simulated</small></h2>
            <dl className="meta">
              <div><dt>{team.currency}</dt><dd>{team.balance.toLocaleString()} · {team.tier}</dd></div>
              {team.next_tier && <div><dt>Next tier</dt><dd>{team.next_tier.points_to_go.toLocaleString()} to {team.next_tier.tier}</dd></div>}
            </dl>
          </>
        )}
        {earned && earned.earnings.length > 0 && (
          <>
            <h2 className="spaced">Dining earnings</h2>
            <ul className="list compact">
              {earned.earnings.slice(0, 5).map((e) => (
                <li key={e.reference}><span>{e.partner_id} · {dollars(e.amount_cents)}</span><span>+{e.points.toLocaleString()} {e.program === 'LAVA' ? 'team' : 'Bilt'}{e.status && e.status !== 'earned' ? ` (${e.status})` : ''}</span></li>
              ))}
            </ul>
          </>
        )}
      </section>

      <details className="card dev-notes">
        <summary><h2>Developer notes: what Bilt's APIs couldn't do yet</h2></summary>
        <p className="muted small">Logged automatically by the backend: our product roadmap for the judges.</p>
        {loadFailed ? <p className="error small">Couldn't load. Reload the page to try again.</p>
          : !gaps ? <p className="muted">{online === false ? 'Backend offline.' : 'Loading…'}</p> : gaps.length === 0 ? <p className="muted">Nothing logged yet.</p> : (
          <ul className="list">
            {gaps.map((g) => (
              <li key={g.id}><div className="grow"><strong>{g.description}</strong><span className="muted">{g.area} · seen {g.count}×</span></div></li>
            ))}
          </ul>
        )}
      </details>
    </div>
    </div>
  )
}

/** Entry to the Customize page: the member's tier and how many skins it unlocks. */
function CustomizeCard() {
  const { look, tier, points, wornSkin } = useStore()
  const open = SKINS.filter((s) => isUnlocked(s.tier, tier.id)).length
  return (
    <section className="card custom-entry">
      <div>
        <h2>Your concierge</h2>
        <p><strong>{look.name}</strong> in {skinById(wornSkin)?.name ?? 'Tuxedo'}</p>
        <p className="muted small">{tier.name} tier · {points.total.toLocaleString()} points · {open} of {SKINS.length} skins unlocked</p>
      </div>
      <Link className="button" to="/customize">Customize</Link>
    </section>
  )
}

/** Link the Bilt member to their LAVA team profile. The consent scope decides what the concierge may use. */
function LavaCard({ fanId, refreshFan }: { fanId: string | null; refreshFan: () => void }) {
  const [fan, setFan] = useState(fanId ?? '')
  const [member, setMember] = useState(api.DEMO_MEMBER)
  const [scope, setScope] = useState<api.ConsentScope>('profile_and_checkins')
  const [msg, setMsg] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => { if (fanId) setFan(fanId) }, [fanId]) // the linked fan arrives after the first paint

  async function link() {
    if (busy) return
    setBusy(true)
    setMsg(null)
    try {
      const r = await api.linkAccounts(member.trim(), fan.trim(), scope)
      setMsg(r.status === 'linked' || r.status === 'ok' ? 'Linked.' : `Result: ${r.status}`)
      refreshFan()
    } catch (e) {
      setMsg(e instanceof Error ? e.message : String(e))
    }
    setBusy(false)
  }

  return (
    <form className="card" onSubmit={(e) => { e.preventDefault(); void link() }}>
      <h2>Team account <small className="tag">simulated</small></h2>
      {fanId ? <p>Linked to fan <code>{fanId}</code>. Perks, team points and dining earning use this profile.</p>
        : <p className="muted">Not linked yet. Link your Bilt member to a team profile to see perks and earn at dining partners.</p>}
      <div className="row">
        <label className="field grow"><span className="label">Bilt member</span><input value={member} onChange={(e) => setMember(e.target.value)} placeholder="BLT-1004" /></label>
        <label className="field grow"><span className="label">Team fan ID</span><input value={fan} onChange={(e) => setFan(e.target.value)} placeholder="LVA-2004" /></label>
      </div>
      <div className="field">
        <span className="label">What the concierge may use</span>
        <div className="chips">
          {([['profile_only', 'Profile'], ['profile_and_checkins', 'Profile + check-ins'], ['full', 'Everything']] as const).map(([v, label]) => (
            <button key={v} type="button" className={`chip ${scope === v ? 'on' : ''}`} aria-pressed={scope === v} onClick={() => setScope(v)}>{scope === v ? '✓ ' : ''}{label}</button>
          ))}
        </div>
        <p className="muted small">Earning Bilt Points at a dining partner needs "Profile + check-ins" or "Everything".</p>
      </div>
      <div className="row end">
        {msg && <span className="muted small grow">{msg}</span>}
        <button type="submit" disabled={busy || !member.trim() || !fan.trim()}>{fanId ? 'Update link' : 'Link accounts'}</button>
      </div>
    </form>
  )
}
