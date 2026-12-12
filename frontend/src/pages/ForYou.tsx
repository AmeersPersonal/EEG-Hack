import { useEffect, useState } from 'react'
import * as api from '../api'
import { useStore } from '../store'
import type { Suggestion } from '../types'
import { PickRow, SampleTag } from './shared'

const TOPICS = ['basketball', 'dining', 'travel', 'hotel', 'coffee', 'parking', 'premium', 'merch']

export default function ForYou() {
  const { cart } = useStore()
  const [likes, setLikes] = useState<string[]>(['basketball', 'dining'])
  const [picks, setPicks] = useState<api.Result<Suggestion[]> | null>(null)

  useEffect(() => {
    api.suggestions({ preferences: likes, bought: cart.map((c) => c.id) }).then(setPicks)
  }, [likes])

  const flip = (t: string) => setLikes((l) => (l.includes(t) ? l.filter((x) => x !== t) : [...l, t]))

  return (
    <section className="card">
      <div className="head"><h2>Picked for you <SampleTag show={!!picks && !picks.live} /></h2></div>
      <p className="muted">What are you into? Picks re-rank from your interests and what similar shoppers bought.</p>
      <div className="chips" role="group" aria-label="Your interests">
        {TOPICS.map((t) => (
          <button key={t} className={`chip ${likes.includes(t) ? 'on' : ''}`} aria-pressed={likes.includes(t)} onClick={() => flip(t)}>{t}</button>
        ))}
      </div>
      {!picks ? <p className="muted">Loading…</p> : picks.data.length === 0 ? <p className="muted">No suggestions yet.</p> : (
        <ul className="list">{picks.data.map((s) => <PickRow key={s.id} s={s} />)}</ul>
      )}
    </section>
  )
}
