import { useEffect, useState } from 'react'
import * as api from '../api'
import { dollars, useStore } from '../store'
import type { Accounts, Gap, PartnerEarnings, TeamPoints } from '../types'
import { OUTFITS, readyOutfits } from '../pigeon/look'

export default function Account() {
  const { online, signedIn, refreshAuth, signIn, signInError, fanId, refreshFan } = useStore()
  const [accounts, setAccounts] = useState<Accounts | null>(null)
  const [gaps, setGaps] = useState<Gap[] | null>(null)
  const [team, setTeam] = useState<TeamPoints | null>(null)
  const [earned, setEarned] = useState<PartnerEarnings | null>(null)

  useEffect(() => {
    if (!online) return
    api.rewards().then(setAccounts, () => setAccounts(null))
    api.gaps().then(setGaps, () => setGaps(null))
  }, [online])

  useEffect(() => {
    if (!online || !fanId) return
    api.teamPoints(fanId).then(setTeam, () => setTeam(null))
    api.partnerEarnings(fanId).then(setEarned, () => setEarned(null))
  }, [online, fanId])

  return (
    <div className="stack">
    <LookCard />
    {online && <LavaCard fanId={fanId} refreshFan={refreshFan} />}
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

      <section className="card">
        <h2>What Bilt's APIs couldn't do yet</h2>
        <p className="muted small">Logged automatically by the backend: our product roadmap for the judges.</p>
        {!gaps ? <p className="muted">{online ? 'Loading…' : 'Backend offline.'}</p> : gaps.length === 0 ? <p className="muted">Nothing logged yet.</p> : (
          <ul className="list">
            {gaps.map((g) => (
              <li key={g.id}><div className="grow"><strong>{g.description}</strong><span className="muted">{g.area} · seen {g.count}×</span></div></li>
            ))}
          </ul>
        )}
      </section>
    </div>
    </div>
  )
}

/** Name the pigeon and pick its outfit. The live pigeon stands in this card as the preview. */
function LookCard() {
  const { look, setLook } = useStore()
  const [ready, setReady] = useState<Set<string> | null>(null)
  useEffect(() => {
    readyOutfits().then(setReady)
  }, [])
  return (
    <section className="card look-card">
      <div className="look-preview" aria-hidden="true"><div id="pigeon-perch" data-size="215" /></div>
      <div className="stack-sm">
        <h2>Your concierge</h2>
        <label className="field">
          <span className="label">Name</span>
          <input value={look.name} maxLength={16} onChange={(e) => setLook({ ...look, name: e.target.value })}
            onBlur={() => !look.name.trim() && setLook({ ...look, name: 'Coo' })} />
        </label>
        <div className="field">
          <span className="label">Outfit{ready && ready.size < OUTFITS.length ? ` · ${ready.size} of ${OUTFITS.length} ready` : ''}</span>
          <div className="chips">
            {OUTFITS.map((o) => {
              const on = look.outfit === o.id
              const soon = ready != null && !ready.has(o.id)
              return (
                <button key={o.id} type="button" className={`chip ${on ? 'on' : ''}`} aria-pressed={on} disabled={soon}
                  title={soon ? 'Coming soon' : undefined} onClick={() => setLook({ ...look, outfit: o.id })}>
                  {o.name}
                </button>
              )
            })}
          </div>
        </div>
      </div>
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

  async function link() {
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
    <section className="card">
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
            <button key={v} type="button" className={`chip ${scope === v ? 'on' : ''}`} aria-pressed={scope === v} onClick={() => setScope(v)}>{label}</button>
          ))}
        </div>
        <p className="muted small">Earning Bilt Points at a dining partner needs "Profile + check-ins" or "Everything".</p>
      </div>
      <div className="row end">
        {msg && <span className="muted small grow">{msg}</span>}
        <button onClick={link} disabled={busy || !member.trim() || !fan.trim()}>{fanId ? 'Update link' : 'Link accounts'}</button>
      </div>
    </section>
  )
}
