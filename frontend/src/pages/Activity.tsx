import { Link } from '../router'
import { useStore } from '../store'
import type { Entry } from '../turns'

// Activity: everything the concierge did and what it plans to do next, plus what it is allowed to do.
// Built from the conversation itself, so it is always in step with the thread.

type Item = { kind: 'did' | 'you' | 'asked'; text: string }

function history(entries: Entry[], name: string): Item[] {
  const items: Item[] = []
  for (const e of entries) {
    if (e.from === 'me') {
      if (e.text.startsWith('Add ')) items.push({ kind: 'you', text: `You approved ${e.text.slice(4)}. ${name} put it in your cart.` })
      else if (e.text.startsWith('Skip ')) items.push({ kind: 'you', text: `You passed on ${e.text.slice(5)}.` })
      else items.push({ kind: 'you', text: `You said “${e.text}”` })
    } else if (e.from === 'concierge') {
      const t = e.turn
      if (t.kind === 'question') items.push({ kind: 'asked', text: `Asked: ${t.question?.prompt || t.say}` })
      else if (t.kind === 'offer' && t.offer) {
        const where = t.offer.partner === 'LAVA' ? 'LAVA team offers' : 'Bilt'
        items.push({ kind: 'did', text: `Checked your profile and ${where}. Found ${t.offer.title}.` })
      } else if (t.kind === 'done') items.push({ kind: 'did', text: 'Wrapped up the plan.' })
    }
  }
  return items
}

export default function Activity() {
  const { entries, current, cart, look, activityOpen, setActivityOpen, busy } = useStore()
  const items = history(entries, look.name)

  const next: string[] = []
  if (busy) next.push(`${look.name} is working on your next step.`)
  else if (current?.kind === 'offer' && current.offer) next.push(`Waiting for your OK on ${current.offer.title}.`)
  else if (current?.kind === 'question') next.push('Waiting for your answer.')
  if (cart.length) next.push(`Checkout for ${cart.length} item${cart.length > 1 ? 's' : ''}: nothing is charged until you confirm on Bilt.`)
  if (!next.length) next.push('Nothing planned yet. Tell me what you have in mind.')

  return (
    <>
      <div className={`scrim ${activityOpen ? 'show' : ''}`} onClick={() => setActivityOpen(false)} aria-hidden="true" />
      <aside className={`activity ${activityOpen ? 'open' : ''}`} aria-label="Activity">
        <div className="activity-head">
          <h2>Activity</h2>
          <button className="link close" onClick={() => setActivityOpen(false)}>Close</button>
        </div>

        <h3 className="sub">Up next</h3>
        <ul className="timeline next">
          {next.map((t) => <li key={t}>{t}</li>)}
        </ul>

        <h3 className="sub">Done so far</h3>
        {items.length === 0 ? <p className="muted">Nothing yet.</p> : (
          <ol className="timeline">
            {[...items].reverse().map((it, i) => <li key={i} className={it.kind}>{it.text}</li>)}
          </ol>
        )}

        <h3 className="sub">What {look.name} can do</h3>
        <ul className="perms">
          <li><span className="yes" />Read your Bilt profile and points (read-only)</li>
          <li><span className="yes" />Search Bilt and LAVA team offers for you</li>
          <li><span className="ask" />Add to your cart, only after you tap Add</li>
          <li><span className="no" />Pay. You always confirm on Bilt yourself</li>
        </ul>
        <Link to="/customize" className="link small" onClick={() => setActivityOpen(false)}>Change how {look.name} looks</Link>
      </aside>
    </>
  )
}
