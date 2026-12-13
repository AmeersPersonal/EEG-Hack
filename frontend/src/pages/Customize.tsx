import { Link } from '../router'
import { PHONE, useMedia } from '../useMedia'
import { useEffect } from 'react'
import { useStore } from '../store'
import { SKINS, type Skin } from '../pigeon/look'
import { TIERS, isUnlocked, nextTier, progress, tierById, type TierId } from '../pigeon/tiers'

// Personalise the concierge: name it and pick a skin. Skins are free; the member's tier (from their points)
// decides which are unlocked. Locked skins can be tried on in the avatar window, but not worn.

export default function Customize() {
  const { look, setLook, tier, points, wornSkin, previewTier, setPreviewTier, tryOn, setTryOn } = useStore()
  const next = nextTier(points.total)
  const shown = tryOn ?? wornSkin
  const shownSkin = SKINS.find((s) => s.id === shown)
  const locked = shownSkin != null && !isUnlocked(shownSkin.tier, tier.id)

  useEffect(() => () => setTryOn(null), [setTryOn]) // leaving the page ends any try-on

  function pick(skin: Skin) {
    if (isUnlocked(skin.tier, tier.id)) {
      setLook({ ...look, outfit: skin.id })
      setTryOn(null)
    } else {
      setTryOn(tryOn === skin.id ? null : skin.id)
    }
  }

  const phone = useMedia(PHONE)
  return (
    <div className="custom">
      <Link to="/account" className="link back">← Back to account</Link>
      <section className="card avatar-window">
        <div className={`window tier-${tier.id}`}>
          <div className="look-preview" aria-hidden="true"><div id="pigeon-perch" data-size={phone ? 210 : 300} /><span className="perch-shadow" style={{ '--s': `${phone ? 210 : 300}px` } as React.CSSProperties} /></div>
          {locked && shownSkin && <p className="try-note" role="status">Trying on · unlocks at {tierById(shownSkin.tier).name}</p>}
        </div>
        <label className="field">
          <span className="label">Name</span>
          <input value={look.name} maxLength={16} onChange={(e) => setLook({ ...look, name: e.target.value })}
            onBlur={() => !look.name.trim() && setLook({ ...look, name: 'Coo' })} />
        </label>
        <p className="muted small">{shownSkin?.name ?? 'Tuxedo'}{locked ? ' (preview)' : ' · wearing'}</p>
      </section>

      <div className="stack">
        <section className="card tier-card">
          <div className="row">
            <div className="grow">
              <span className="label">Your tier</span>
              <h2><span className={`tier-dot tier-${tier.id}`} /> {tier.name}{previewTier && <small className="tag">preview</small>}</h2>
            </div>
            <div className="points-total"><strong>{points.total.toLocaleString()}</strong><span className="muted small"> points</span></div>
          </div>
          <div className="meter" role="progressbar" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(progress(points.total) * 100)} aria-label="Progress to the next tier">
            <span style={{ width: `${Math.round(progress(points.total) * 100)}%` }} />
          </div>
          <p className="muted small">
            {previewTier ? `Previewing ${tier.name}. ` : ''}
            {next ? `${next.toGo.toLocaleString()} points to ${next.tier.name}, which unlocks ${SKINS.filter((s) => s.tier === next.tier.id).length} more ${SKINS.filter((s) => s.tier === next.tier.id).length === 1 ? 'skin' : 'skins'}.` : 'Top tier: every skin is unlocked.'}
          </p>
          <p className="muted small">Points = team points ({points.team.toLocaleString()}) + points earned in this app ({points.app.toLocaleString()}). Skins are free and points are never spent.</p>
          <div className="field">
            <span className="label">Demo: preview a tier</span>
            <div className="chips">
              <button type="button" className={`chip ${previewTier == null ? 'on' : ''}`} aria-pressed={previewTier == null} onClick={() => setPreviewTier(null)}>Mine</button>
              {TIERS.map((t) => (
                <button key={t.id} type="button" className={`chip ${previewTier === t.id ? 'on' : ''}`} aria-pressed={previewTier === t.id} onClick={() => setPreviewTier(t.id as TierId)}>{t.name}</button>
              ))}
            </div>
          </div>
        </section>

        {TIERS.map((t) => (
          <section key={t.id} className="card">
            <h3 className="tier-head"><span className={`tier-dot tier-${t.id}`} /> {t.name} <small className="muted">{t.from === 0 ? 'everyone' : `${t.from.toLocaleString()}+ points`}</small></h3>
            <div className="skins">
              {SKINS.filter((s) => s.tier === t.id).map((s) => {
                const open = isUnlocked(s.tier, tier.id)
                const wearing = s.id === wornSkin
                const trying = s.id === tryOn
                const toGo = Math.max(0, t.from - points.total)
                return (
                  <button key={s.id} type="button" className={`skin ${wearing ? 'on' : ''} ${trying ? 'trying' : ''} ${open ? '' : 'locked'}`}
                    aria-pressed={wearing || trying} onClick={() => pick(s)}
                    title={open ? undefined : `Unlocks at ${t.name} (${toGo.toLocaleString()} points to go). Tap to try it on.`}>
                    <span className="swatch" style={{ background: s.swatch }}>{!open && <svg className="lock" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M7 11V8a5 5 0 0 1 10 0v3M6 11h12v9H6z" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" /></svg>}</span>
                    <span className="skin-name">{s.name}</span>
                    <span className="skin-state muted small">{wearing ? 'Wearing' : trying ? 'Trying on' : open ? 'Unlocked' : previewTier ? `${t.name}` : `${toGo.toLocaleString()} to go`}</span>
                  </button>
                )
              })}
            </div>
          </section>
        ))}
      </div>
    </div>
  )
}
