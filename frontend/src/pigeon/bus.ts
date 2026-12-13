// Tiny bridge between the page and the 3D pigeon layer.
type Deliver = (onArrive: () => void) => Promise<void>
let deliverer: Deliver | null = null
let poker: (() => void) | null = null

export const pigeonBus = {
  /** The stage registers how to run a delivery and how to react to a new turn. */
  register(deliver: Deliver, poke: () => void) {
    deliverer = deliver
    poker = poke
  },
  unregister() {
    deliverer = null
    poker = null
  },
  /**
   * Runs the delivery. `onArrive` fires when the order lands in the cart (that's when to add it).
   * Without a pigeon (no WebGL, model failed), the order is added at once.
   */
  deliver(onArrive: () => void): Promise<void> {
    if (!deliverer) {
      onArrive()
      return Promise.resolve()
    }
    return deliverer(onArrive)
  },
  poke() {
    poker?.()
  },
}
