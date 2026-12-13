import { useEffect, useRef } from 'react'
import { PigeonEngine } from './engine'
import { pigeonBus } from './bus'
import { DEFAULT_LOOK, skinUrl } from './look'

// Full-screen, click-through layer that hosts the 3D pigeon on every page.
// A page says where the pigeon stands with an element id="pigeon-perch" (its bottom-centre is
// where the feet go, data-size its height in px). Without one, it sits small in the bottom corner.

const reducedMotion = () => document.documentElement.dataset.motion === 'reduced'

export default function PigeonStage({ outfit }: { outfit: string }) {
  const host = useRef<HTMLDivElement>(null)
  const engineRef = useRef<PigeonEngine | null>(null)
  const outfitRef = useRef(outfit)
  outfitRef.current = outfit

  // Swap the outfit texture (same model, same rig, same animations).
  useEffect(() => {
    const engine = engineRef.current
    if (engine?.loaded) engine.setOutfit(outfit === DEFAULT_LOOK.outfit ? null : skinUrl(outfit)).catch(() => {})
  }, [outfit])

  useEffect(() => {
    let engine: PigeonEngine
    try {
      engine = new PigeonEngine(reducedMotion())
    } catch {
      return // no WebGL: the site works without the pigeon, orders go straight to the cart
    }
    const el = host.current!
    el.appendChild(engine.canvas)
    let alive = true

    const fit = () => engine.resize(window.innerWidth, window.innerHeight)
    fit()

    let previousPerch: HTMLElement | null | undefined
    let lastKey = ''
    const placePerch = () => {
      // The CSS ground shadow stays on the floor while he is away delivering, so hide it then.
      document.documentElement.classList.toggle('pigeon-away', engine.away)
      const perch = document.getElementById('pigeon-perch')
      let x: number, y: number, size: number
      engine.clipY = null
      if (perch) {
        const r = perch.getBoundingClientRect()
        x = r.left + r.width / 2
        y = r.bottom
        size = Number(perch.dataset.size) || perch.parentElement?.clientHeight || 260
        const peek = Number(perch.dataset.peek) || 0
        if (peek > 0) {
          // waist-up: the ledge is the perch's bottom edge; his feet are below it, hidden by the clip
          if (!perch.dataset.tuck && window.innerWidth <= 820) engine.clipY = y // never clip on desktop
          if (window.innerWidth <= 820) y += peek * size
        }
      } else {
        size = window.innerWidth < 760 ? 70 : 110
        x = window.innerWidth - size * 0.6
        y = window.innerHeight - 8
      }
      const key = `${Math.round(x)}:${Math.round(y)}:${Math.round(size)}`
      const changedPerch = previousPerch !== perch
      if (changedPerch || key !== lastKey) {
        const animate = previousPerch !== undefined && changedPerch
        previousPerch = perch
        lastKey = key
        void engine.setPerch(x, y, size, animate)
      }
    }

    // Zooming reflows the page in several steps and can swap the perch element (desktop <-> phone layout).
    // Treat that as a resize, not a trip: snap him to the settled perch instead of flying to a stale spot.
    let settle = 0
    const onResize = () => {
      fit()
      lastKey = ''
      previousPerch = document.getElementById('pigeon-perch')
      placePerch()
      window.clearTimeout(settle)
      settle = window.setTimeout(() => { fit(); lastKey = ''; previousPerch = document.getElementById('pigeon-perch'); placePerch() }, 180)
    }
    window.addEventListener('resize', onResize)
    // After a tab switch, a scroll or the phone keyboard opening, re-read the perch so he is never left behind.
    const resync = () => { if (document.visibilityState !== 'hidden') { lastKey = ''; placePerch() } }
    document.addEventListener('visibilitychange', resync)
    window.addEventListener('focus', resync)
    window.addEventListener('pageshow', resync)
    window.addEventListener('scroll', resync, { passive: true })
    window.visualViewport?.addEventListener('resize', onResize)
    const onMotion = () => { engine.reduced = reducedMotion() }
    window.addEventListener('bilt-motion', onMotion)

    engine
      .load('/pigeon.glb')
      .then(() => {
        if (!alive) return
        engineRef.current = engine
        if (outfitRef.current !== DEFAULT_LOOK.outfit) engine.setOutfit(skinUrl(outfitRef.current)).catch(() => {})
        placePerch()
        if (new URLSearchParams(window.location.search).has('film')) {
          // test hook: the page's clock is stepped from outside, one frame at a time
          engine.filmMode = true
          ;(window as unknown as { __pigeon: unknown }).__pigeon = {
            step: (dt: number) => {
              placePerch()
              return engine.filmStep(dt)
            },
            play: (name: string, once = true) => engine.filmPlay(name as never, once),
            deliver: () => engine.deliver(),
            debug: () => engine.filmDebug(),
          }
        } else engine.start(placePerch)
        pigeonBus.register(
          (onArrive) => {
            let arrived = false
            const arrive = () => {
              if (!arrived) {
                arrived = true
                onArrive()
              }
            }
            engine.onThrow = (from) => flyToCart(from, arrive)
            return engine.deliver().finally(arrive)
          },
          () => engine.poke(),
        )
      })
      .catch(() => {
        // model missing or failed: keep the page usable without the pigeon
        if (alive) engine.canvas.remove()
      })

    return () => {
      alive = false
      engineRef.current = null
      pigeonBus.unregister()
      window.clearTimeout(settle)
      window.removeEventListener('resize', onResize)
      document.removeEventListener('visibilitychange', resync)
      window.removeEventListener('focus', resync)
      window.removeEventListener('pageshow', resync)
      window.removeEventListener('scroll', resync)
      window.visualViewport?.removeEventListener('resize', onResize)
      window.removeEventListener('bilt-motion', onMotion)
      engine.dispose()
      engine.canvas.remove()
    }
  }, [])

  return <div ref={host} className="pigeon-layer" aria-hidden="true" />
}

/** The thrown order: a small white box with a black ribbon that arcs from the pigeon into the cart icon. */
function flyToCart(from: { x: number; y: number }, onArrive: () => void) {
  const cart = document.getElementById('cart-link')
  if (!cart) {
    onArrive()
    return
  }
  const to = cart.getBoundingClientRect()
  const tx = to.left + to.width / 2
  const ty = to.top + to.height / 2
  const parcel = document.createElement('div')
  parcel.className = 'parcel'
  document.body.appendChild(parcel)
  const midX = (from.x + tx) / 2
  const midY = Math.min(from.y, ty) - 160
  const anim = parcel.animate(
    [
      { transform: `translate(${from.x}px, ${from.y}px) rotate(0deg) scale(1)` },
      { transform: `translate(${midX}px, ${midY}px) rotate(220deg) scale(1.1)`, offset: 0.5 },
      { transform: `translate(${tx}px, ${ty}px) rotate(400deg) scale(0.5)` },
    ],
    { duration: 750, easing: 'cubic-bezier(.3,.1,.6,1)', fill: 'forwards' },
  )
  anim.onfinish = () => {
    parcel.remove()
    cart.classList.remove('bump')
    void cart.offsetWidth // restart the bump animation
    cart.classList.add('bump')
    onArrive()
  }
}
