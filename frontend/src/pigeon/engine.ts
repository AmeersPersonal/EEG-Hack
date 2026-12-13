import * as THREE from 'three'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'
import { clone as cloneSkinned } from 'three/examples/jsm/utils/SkeletonUtils.js'
import { RoomEnvironment } from 'three/examples/jsm/environments/RoomEnvironment.js'

// The pigeon: one transparent, full-screen three.js layer. It stands on a "perch" (a DOM element
// the page points it at), plays idle clips at random, looks at the cursor, naps when nobody's
// around, and runs the delivery: fly out → come back small → grab → throw at the cart → pop up.

export type Clip =
  | 'idle' | 'bob' | 'look_around' | 'fix_tie' | 'push_glasses' | 'peck' | 'preen' | 'tap_foot'
  | 'check_watch' | 'nap' | 'walk' | 'fly' | 'grab' | 'throw' | 'land' | 'pop_up' | 'talk'

const LOOPS: Clip[] = ['idle', 'tap_foot', 'nap', 'walk', 'fly']
const RANDOM_IDLES: Clip[] = ['bob', 'look_around', 'fix_tie', 'push_glasses', 'peck', 'preen', 'bob']
const CAMERA_Z = 12

type Ease = 'in' | 'out' | 'inout'
type Tween = { from: THREE.Vector3; to: THREE.Vector3 | 'perch'; s0: number; s1: number; t: number; dur: number; ease: Ease; arc: number; done: () => void }

export class PigeonEngine {
  readonly canvas: HTMLCanvasElement
  private renderer: THREE.WebGLRenderer
  private scene = new THREE.Scene()
  private camera: THREE.PerspectiveCamera
  private timer = new THREE.Timer()
  private root = new THREE.Group() // moved around the screen
  private model?: THREE.Object3D
  private mixer?: THREE.AnimationMixer
  private actions = new Map<Clip, THREE.AnimationAction>()
  private current?: THREE.AnimationAction
  private head?: THREE.Object3D
  private animatedHead = new THREE.Quaternion()
  private prop?: THREE.Object3D
  private parcel: THREE.Group
  private tween?: Tween
  private raf = 0
  private pointer: THREE.Vector2 | null = null // null until the mouse moves
  private lastInput = performance.now()
  private nextIdleAt = performance.now() + 4000
  private oneShot = false
  /** Running weight transitions per action (see blendWeights). All share one clock, so weights sum to 1. */
  private targets = new Map<THREE.AnimationAction, { from: number; to: number }>()
  private fade = 0.3
  private fadeT = 1
  private look = { x: 0, y: 0, w: 0 }
  private yaw = { cur: 0, target: 0 }
  private napping = false
  private busy = false
  private onPerch = true
  private sizePx = 260
  private modelHeight = 1
  private key!: THREE.DirectionalLight
  private rim!: THREE.DirectionalLight
  private fill!: THREE.DirectionalLight
  private shadow!: THREE.Mesh
  private perch = new THREE.Vector3()
  reduced: boolean
  /** Screen y (px from the top) below which he is not drawn: the page's ledge, so he can show waist-up. */
  clipY: number | null = null

  /** Called mid-throw with the parcel's screen position, so the page can fly it to the cart. */
  onThrow?: (screen: { x: number; y: number }) => void

  constructor(reducedMotion: boolean) {
    this.reduced = reducedMotion
    this.canvas = document.createElement('canvas')
    this.renderer = new THREE.WebGLRenderer({ canvas: this.canvas, alpha: true, antialias: true })
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2))
    this.renderer.outputColorSpace = THREE.SRGBColorSpace
    this.renderer.toneMapping = THREE.AgXToneMapping // same filmic curve as the Blender look-dev renders
    this.renderer.toneMappingExposure = 1.12
    this.renderer.shadowMap.enabled = true
    this.renderer.shadowMap.type = THREE.PCFShadowMap
    this.camera = new THREE.PerspectiveCamera(30, 1, 0.1, 200)
    this.camera.position.set(0, 0, CAMERA_Z)
    this.setupLights()
    this.scene.add(this.root)
    this.parcel = makeParcel()
    this.parcel.visible = false
    this.scene.add(this.parcel)
    window.addEventListener('pointermove', this.onPointer)
    window.addEventListener('keydown', this.onKey)
    this.canvas.addEventListener('webglcontextlost', this.onContextLost)
    this.canvas.addEventListener('webglcontextrestored', this.onContextRestored)
  }

  /**
   * Lighting: "soft golden hour", matched to the Blender look-dev render Saba picked, a little weaker.
   * - Key: warm peach, high and to the left, casting soft shadows on the bird itself (under the head and
   *   beak, under the arms, in the jacket folds). Real-time, so the shadows follow every pose.
   * - Rim: soft gold from behind and to the right, to lift the silhouette off the white page.
   * - Fill: a weak cool lavender from the right, so the shadow side stays readable but stays a shadow.
   * - Dim warm sky/ground bounce and studio reflections; AgX tone mapping like Blender.
   */
  private buildEnvironment() {
    const pmrem = new THREE.PMREMGenerator(this.renderer)
    this.scene.environment?.dispose()
    this.scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture
    this.scene.environmentIntensity = 0.13
    pmrem.dispose()
  }

  /** The browser can take the GPU away from an idle tab. Hide the canvas and stop drawing, then rebuild when it is given back. */
  private lost = false
  private onContextLost = (e: Event) => { e.preventDefault(); this.lost = true; this.canvas.style.visibility = 'hidden' }
  private onContextRestored = () => {
    try { this.buildEnvironment() } catch { /* the bird still draws without reflections */ }
    this.lost = false
    this.canvas.style.visibility = ''
  }

  private setupLights() {
    this.buildEnvironment()

    this.key = new THREE.DirectionalLight(0xffd6b0, 4.0)
    this.key.castShadow = true
    this.key.shadow.mapSize.set(2048, 2048)
    this.key.shadow.radius = 4
    this.key.shadow.blurSamples = 16
    this.key.shadow.bias = -0.0004
    this.scene.add(this.key, this.key.target)

    this.fill = new THREE.DirectionalLight(0xc4ccff, 0.34)
    this.scene.add(this.fill, this.fill.target)

    this.rim = new THREE.DirectionalLight(0xffcf7a, 3.1)
    this.scene.add(this.rim, this.rim.target)

    const bounce = new THREE.HemisphereLight(0xfff0e0, 0xb39c88, 0.2)
    this.scene.add(bounce)

    // Soft contact shadow: a blurred oval painted once into a small texture, lying under the feet.
    const c = document.createElement('canvas')
    c.width = c.height = 128
    const g = c.getContext('2d')!
    const grad = g.createRadialGradient(64, 64, 4, 64, 64, 64)
    grad.addColorStop(0, 'rgba(0,0,0,0.42)')
    grad.addColorStop(0.45, 'rgba(0,0,0,0.18)')
    grad.addColorStop(1, 'rgba(0,0,0,0)')
    g.fillStyle = grad
    g.fillRect(0, 0, 128, 128)
    const tex = new THREE.CanvasTexture(c)
    this.shadow = new THREE.Mesh(new THREE.PlaneGeometry(1, 1), new THREE.MeshBasicMaterial({ map: tex, transparent: true, depthWrite: false, toneMapped: false }))
    this.shadow.rotation.x = -Math.PI / 2
    this.shadow.renderOrder = -1
  }

  /** Keep the lights aimed at the pigeon wherever it is; the key follows the cursor a little. */
  private aimLights() {
    const s = Math.max(1e-3, this.root.scale.x * this.modelHeight) // never let the shadow camera collapse to zero size
    const target = this.root.position.clone().add(new THREE.Vector3(0, s * 0.55, 0))
    let px = 0, py = 0
    if (this.pointer) {
      px = (this.pointer.x / Math.max(1, this.canvas.clientWidth)) * 2 - 1
      py = (this.pointer.y / Math.max(1, this.canvas.clientHeight)) * 2 - 1
    }
    // key: up and to the left, ~50 degrees off the camera axis; drifts a little with the cursor
    this.key.position.copy(target).add(new THREE.Vector3((-2.6 + px * 0.6) * s, (2.6 - py * 0.4) * s, 2.2 * s))
    this.key.target.position.copy(target)
    const cam = this.key.shadow.camera
    cam.left = cam.bottom = -s * 0.75
    cam.right = cam.top = s * 0.75
    cam.near = s * 0.5
    cam.far = s * 8
    cam.updateProjectionMatrix()
    this.key.shadow.normalBias = s * 0.012
    this.fill.position.copy(target).add(new THREE.Vector3(2.4 * s, 0.6 * s, 2.0 * s))
    this.fill.target.position.copy(target)
    this.rim.position.copy(target).add(new THREE.Vector3(1.2 * s, 2.0 * s, -2.8 * s))
    this.rim.target.position.copy(target)
  }


  private body: THREE.MeshStandardMaterial | null = null
  private defaultMap: THREE.Texture | null = null
  private outfitMap: THREE.Texture | null = null
  /** True while he is off his perch (flying to a new spot or delivering), so the page can hide the floor shadow. */
  get away() {
    return this.busy || !this.onPerch
  }
  get loaded() {
    return this.model != null
  }

  /** Put on an outfit texture baked to this model's UVs; null = the outfit inside the GLB (tux). */
  async setOutfit(url: string | null) {
    if (!this.body) return
    let map = this.defaultMap
    if (url) {
      map = await new THREE.TextureLoader().loadAsync(url)
      map.flipY = false // glTF UV convention
      map.colorSpace = THREE.SRGBColorSpace
      map.anisotropy = this.renderer.capabilities.getMaxAnisotropy()
    }
    this.outfitMap?.dispose()
    this.outfitMap = url ? map : null
    this.body.map = map
    this.body.needsUpdate = true
  }

  async load(url: string) {
    const gltf = await new GLTFLoader().loadAsync(url)
    const model = cloneSkinned(gltf.scene)
    model.traverse((o) => {
      if ((o as THREE.Mesh).isMesh) {
        const mesh = o as THREE.Mesh
        mesh.frustumCulled = false
        mesh.castShadow = true
        mesh.receiveShadow = true
        const mats = Array.isArray(mesh.material) ? mesh.material : [mesh.material]
        mats.forEach((m) => {
          const std = m as THREE.MeshStandardMaterial
          if (std.map) std.map.anisotropy = this.renderer.capabilities.getMaxAnisotropy()
          if (std.map && !this.body) {
            this.body = std // the suit + feathers texture: outfits swap this map
            this.defaultMap = std.map
          }
          std.envMapIntensity = 1
          std.roughness = Math.min(std.roughness, 0.6) // a little sheen so facet edges catch the key light
        })
      }
    })
    this.model = model
    this.root.add(model)
    // measure the model so sizing works for any export
    const box = new THREE.Box3().setFromObject(model)
    this.modelHeight = Math.max(0.01, box.max.y - box.min.y)
    this.shadow.scale.set(this.modelHeight * 0.85, this.modelHeight * 0.38, 1)
    this.shadow.position.y = 0.002
    this.root.add(this.shadow)
    this.parcel.scale.setScalar(this.modelHeight / 3.2)
    this.head = model.getObjectByName('head')
    this.prop = model.getObjectByName('prop')
    this.mixer = new THREE.AnimationMixer(model)
    for (const clip of gltf.animations) {
      const action = this.mixer.clipAction(clip)
      const name = clip.name as Clip
      if (LOOPS.includes(name)) action.setLoop(THREE.LoopRepeat, Infinity)
      else {
        action.setLoop(THREE.LoopOnce, 1)
        action.clampWhenFinished = true
      }
      this.actions.set(name, action)
    }
    this.play('idle')
  }

  start(placePerch: () => void) {
    const tick = (t: number) => {
      this.raf = requestAnimationFrame(tick)
      this.timer.update(t)
      placePerch()
      this.update(Math.min(this.timer.getDelta(), 0.05))
    }
    this.raf = requestAnimationFrame(tick)
  }

  dispose() {
    cancelAnimationFrame(this.raf)
    window.removeEventListener('pointermove', this.onPointer)
    window.removeEventListener('keydown', this.onKey)
    this.canvas.removeEventListener('webglcontextlost', this.onContextLost)
    this.canvas.removeEventListener('webglcontextrestored', this.onContextRestored)
    this.renderer.dispose()
    this.renderer.forceContextLoss()
  }

  resize(w: number, h: number) {
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2)) // zooming changes it
    this.renderer.setSize(w, h, false)
    this.camera.aspect = w / h
    this.camera.updateProjectionMatrix()
  }

  /** Follow the same perch while it scrolls. Fly only when the page supplies a different perch. */
  async setPerch(x: number, y: number, heightPx: number, animate: boolean) {
    this.sizePx = heightPx
    const target = this.screenToWorld(x, y, 0)
    this.perch.copy(target)
    if (!this.onPerch) return
    const far = this.root.position.distanceTo(target) > 1.5
    if (!this.model || this.busy || !animate || !far || this.reduced) {
      this.standOnPerch()
      return
    }
    this.busy = true
    this.onPerch = false
    this.face(target.x - this.root.position.x)
    this.play('fly')
    this.shadow.visible = false
    const mid = this.root.position.clone().lerp(target, 0.5).add(new THREE.Vector3(0, 1.2, 0))
    await this.moveTo(mid, this.root.scale.x, 0.6, 'in')
    await this.moveTo('perch', this.scaleFor(heightPx, 0), 0.6, 'out')
    this.standOnPerch()
    this.face(0)
    this.shadow.visible = true
    await this.playOnce('land')
    this.play('idle')
    this.busy = false
  }

  private standOnPerch() {
    this.onPerch = true
    this.root.position.copy(this.perch)
    this.root.scale.setScalar(this.scaleFor(this.sizePx, 0))
  }

  /** The add-to-cart routine. Resolves when the pigeon is back on its perch. */
  async deliver(): Promise<void> {
    if (!this.model) return
    if (this.reduced) {
      this.onThrow?.(this.worldToScreen(this.root.position.clone().add(new THREE.Vector3(0, this.root.scale.x * this.modelHeight * 0.5, 0))))
      return
    }
    this.busy = true
    this.onPerch = false
    this.wake()
    const home = this.perch.clone()
    const homeScale = this.scaleFor(this.sizePx, 0)
    const homeScreen = this.worldToScreen(home)
    const exitDir = home.x >= 0 ? 1 : -1
    const view = this.viewHalf(0)
    // 1. fly up and out of the screen
    this.face(exitDir)
    this.play('fly')
    this.shadow.visible = false
    await this.moveTo(new THREE.Vector3(home.x + exitDir * (view.w + 2), home.y + view.h * 0.9, 0), homeScale, 0.9, 'in', view.h * 0.15)
    // 2. come back in smaller, further away
    const depth = -16
    const farView = this.viewHalf(depth)
    // same screen x as home, a bit higher (further back on the "ground"); same world size, so it looks smaller
    const farSpot = this.screenToWorld(homeScreen.x, homeScreen.y - this.sizePx * 0.55, depth)
    const farScale = homeScale
    this.root.position.set(farSpot.x + exitDir * (farView.w + 3), farSpot.y + farView.h * 0.5, depth)
    this.root.scale.setScalar(farScale)
    this.face(-exitDir)
    await this.moveTo(farSpot, farScale, 1.1, 'out', farView.h * 0.12)
    this.face(0)
    this.shadow.visible = true
    // the order is waiting on the ground next to it
    this.parcel.visible = true
    this.parcel.scale.setScalar(farScale * this.modelHeight / 3.2)
    // right where the grab clip's hands reach (0.5 in front, at parcel height)
    this.parcel.position.copy(farSpot).add(new THREE.Vector3(0, 0.08 * farScale, 0.5 * farScale))
    await this.playOnce('land')
    // 3. grab it
    const grab = this.playOnce('grab')
    await wait(380)
    this.attachParcel(true)
    await grab
    // 4. throw it at the cart
    const throwDone = this.playOnce('throw')
    await wait(500)
    const at = new THREE.Vector3()
    this.parcel.getWorldPosition(at)
    this.attachParcel(false)
    this.parcel.visible = false
    this.onThrow?.(this.worldToScreen(at))
    await throwDone
    // 5. off screen again, then pop up from the bottom at home
    this.face(-exitDir)
    this.play('fly')
    this.shadow.visible = false
    await this.moveTo(new THREE.Vector3(farSpot.x - exitDir * (farView.w + 3), farSpot.y + farView.h, depth), farScale, 0.85, 'in', farView.h * 0.1)
    this.face(0)
    this.standOnPerch()
    this.shadow.visible = true
    await this.playOnce('pop_up')
    this.play('idle')
    this.busy = false
  }

  // ---------- test hooks (used by ?film to step the clock frame by frame) ----------
  filmMode = false
  filmStep(dt: number): string {
    this.update(dt)
    return this.canvas.toDataURL('image/png')
  }
  filmDebug() {
    const hips = this.model?.getObjectByName('hips')
    return {
      hips: hips?.quaternion.toArray().map((x) => +x.toFixed(3)),
      actions: [...this.actions].filter(([, a]) => a.isScheduled()).map(([n, a]) => `${n}:${a.getEffectiveWeight().toFixed(2)}${a.paused ? '(p)' : ''}`),
      clips: [...this.actions.keys()].join(','),
    }
  }
  filmPlay(name: Clip, once = true) {
    if (once) this.playOnce(name).then(() => this.play('idle'))
    else this.play(name)
  }

  /** Something happened on the page (a new turn): wake up and say it (the beak chatters). */
  poke() {
    this.wake()
    if (!this.busy && !this.oneShot) this.playOnce('talk').then(() => { if (!this.busy && !this.oneShot) this.play('idle') })
  }

  // ---------- internals ----------

  private update(dt: number) {
    this.blendWeights(dt)
    this.mixer?.update(dt)
    this.stepTween(dt)
    this.aimLights()
    this.turn(dt)
    this.idleBrain()
    if (this.parcel.visible && this.parcel.parent === this.scene) {
      this.parcel.rotation.y += dt * 0.6
    }
    // The mixer can skip writing an unchanged keyframe. Keep the cursor offset out
    // of the animation pose so it cannot accumulate on those frames.
    const head = this.head
    if (head) {
      this.animatedHead.copy(head.quaternion)
      this.lookAtPointer(dt)
    }
    const clip = this.clipY != null && !this.away && !this.filmMode
    this.renderer.setScissorTest(clip)
    if (clip) {
      const h = this.canvas.clientHeight
      const keep = Math.max(0, Math.min(h, this.clipY as number))
      this.renderer.setScissor(0, h - keep, this.canvas.clientWidth, keep)
    }
    if (this.lost) return
    try {
      this.renderer.render(this.scene, this.camera)
    } finally {
      head?.quaternion.copy(this.animatedHead)
    }
  }

  private idleBrain() {
    if (!this.model || this.busy || this.oneShot || this.filmMode) return
    const now = performance.now()
    const quiet = now - this.lastInput
    if (quiet > 45000) {
      if (!this.napping) {
        this.napping = true
        this.play('nap', 0.8)
      }
      return
    }
    if (now < this.nextIdleAt) return
    this.nextIdleAt = now + 4000 + Math.random() * 5000
    const pool: Clip[] = quiet > 20000 ? ['tap_foot', 'check_watch', 'look_around'] : RANDOM_IDLES
    const clip = pool[Math.floor(Math.random() * pool.length)]
    if (clip === 'tap_foot') {
      this.play('tap_foot')
      setTimeout(() => { if (!this.busy && !this.oneShot && !this.napping) this.play('idle') }, 2400)
    } else {
      this.playOnce(clip).then(() => { if (!this.busy && !this.napping) this.play('idle') })
    }
  }

  private wake() {
    this.lastInput = performance.now()
    if (this.napping) {
      this.napping = false
      if (!this.busy) this.playOnce('bob').then(() => { if (!this.busy && !this.oneShot) this.play('idle') })
    }
  }

  private onPointer = (e: PointerEvent) => {
    this.pointer = new THREE.Vector2(e.clientX, e.clientY)
    this.wake()
  }

  private onKey = () => this.wake()

  /** Head follows the cursor, eased; the effect fades in/out instead of switching (no snaps). */
  private lookAtPointer(dt: number) {
    // A single NaN here (zero-size pigeon mid-flight, odd pointer event) would stick in `look` forever and
    // fold the head bone into nothing: the body renders, the head vanishes. Guard every input and reset.
    if (!this.head || this.root.scale.x < 1e-3) return
    if (!Number.isFinite(this.look.x + this.look.y + this.look.w)) this.look = { x: 0, y: 0, w: 0 }
    const allowed = !this.reduced && !!this.pointer && !this.busy && !this.napping && !this.oneShot
    if (allowed) {
      const me = this.worldToScreen(this.root.position.clone().add(new THREE.Vector3(0, this.root.scale.x * this.modelHeight * 0.85, 0)))
      const tx = THREE.MathUtils.clamp((this.pointer!.x - me.x) / 700, -1, 1)
      const ty = THREE.MathUtils.clamp((this.pointer!.y - me.y) / 700, -1, 1)
      if (!Number.isFinite(tx + ty)) return
      const k = 1 - Math.exp(-dt * 5)
      this.look.x += (tx - this.look.x) * k
      this.look.y += (ty - this.look.y) * k
    }
    this.look.w += ((allowed ? 1 : 0) - this.look.w) * (1 - Math.exp(-dt * 3))
    if (this.look.w < 0.001) return
    // Turn in world terms (yaw about world up, nod about world right), expressed in the parent bone's space.
    const parent = this.head.parent!
    const toParent = parent.getWorldQuaternion(new THREE.Quaternion()).invert()
    const up = new THREE.Vector3(0, 1, 0).applyQuaternion(toParent)
    const right = new THREE.Vector3(1, 0, 0).applyQuaternion(toParent)
    const q = new THREE.Quaternion().setFromAxisAngle(up, this.look.x * 0.45 * this.look.w)
      .multiply(new THREE.Quaternion().setFromAxisAngle(right, this.look.y * 0.2 * this.look.w))
    if (!Number.isFinite(q.x + q.y + q.z + q.w)) return
    this.head.quaternion.premultiply(q)
  }

  /**
   * Cross-fade with a smoothstep curve: every transition starts and ends gently (an exponential or
   * linear fade jumps at its first frame). All actions share one transition clock, so their weights
   * always sum to 1 and no frame ever shows the bind pose.
   */
  private blendWeights(dt: number) {
    if (!this.targets.size) return
    this.fadeT = Math.min(1, this.fadeT + dt / this.fade)
    const t = this.fadeT
    const k = t * t * (3 - 2 * t)
    for (const [action, tr] of this.targets) {
      action.setEffectiveWeight(tr.from + (tr.to - tr.from) * k)
      if (t >= 1) {
        if (tr.to === 0) action.stop()
        this.targets.delete(action)
      }
    }
  }


  /** Turn toward the travel direction smoothly instead of snapping 90 degrees. */
  private turn(dt: number) {
    if (!this.model) return
    this.yaw.cur += (this.yaw.target - this.yaw.cur) * (1 - Math.exp(-dt * 9))
    this.model.rotation.y = this.yaw.cur
  }


  private play(name: Clip, fade = 0.3) {
    const next = this.actions.get(name)
    if (!next) return
    if (next === this.current && next.isRunning() && !this.targets.has(next) && LOOPS.includes(name)) return
    const first = !this.current
    const w = next.isScheduled() ? next.getEffectiveWeight() : 0
    next.reset().setEffectiveTimeScale(1).play()
    next.setEffectiveWeight(first ? 1 : w)
    this.targets.clear()
    if (!first) {
      // Every action that still contributes, including a finished one-shot paused on its last frame
      // (three.js doesn't count those as "running", but they keep blending until faded out).
      for (const a of this.actions.values()) {
        if (a !== next && a.isScheduled() && a.getEffectiveWeight() > 0) this.targets.set(a, { from: a.getEffectiveWeight(), to: 0 })
      }
      this.targets.set(next, { from: w, to: 1 })
      this.fade = fade
      this.fadeT = 0
    }
    this.current = next
    this.oneShot = false
  }



  private playOnce(name: Clip): Promise<void> {
    const action = this.actions.get(name)
    if (!action || !this.mixer) return Promise.resolve()
    this.play(name, 0.22)
    this.oneShot = true
    return new Promise((resolve) => {
      const done = (e: { action: THREE.AnimationAction }) => {
        if (e.action !== action) return
        this.mixer!.removeEventListener('finished', done)
        this.oneShot = false
        resolve()
      }
      this.mixer!.addEventListener('finished', done)
    })
  }

  /** Travel along a gentle arc: speeds up leaving ('in'), slows down arriving ('out'). */
  private moveTo(to: THREE.Vector3 | 'perch', scale: number, seconds: number, ease: Ease = 'inout', arc = 0): Promise<void> {
    return new Promise((done) => {
      this.tween = { from: this.root.position.clone(), to: to === 'perch' ? to : to.clone(), s0: this.root.scale.x, s1: scale, t: 0, dur: seconds, ease, arc, done }
    })
  }

  private stepTween(dt: number) {
    const tw = this.tween
    if (!tw) return
    tw.t = Math.min(1, tw.t + dt / tw.dur)
    const t = tw.t
    const k = tw.ease === 'in' ? t * t * t : tw.ease === 'out' ? 1 - Math.pow(1 - t, 3) : t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2
    const target = tw.to === 'perch' ? this.perch : tw.to
    const scale = tw.to === 'perch' ? this.scaleFor(this.sizePx, 0) : tw.s1
    this.root.position.lerpVectors(tw.from, target, k)
    this.root.position.y += Math.sin(Math.PI * k) * tw.arc
    this.root.scale.setScalar(THREE.MathUtils.lerp(tw.s0, scale, k))
    if (tw.t >= 1) {
      this.tween = undefined
      tw.done()
    }
  }


  /** dir > 0: face right, < 0: face left, 0: face the viewer. */
  private face(dir: number) {
    this.yaw.target = dir > 0 ? Math.PI / 2 : dir < 0 ? -Math.PI / 2 : 0
  }

  private attachParcel(held: boolean) {
    if (!this.prop) return
    if (held) {
      this.prop.attach(this.parcel)
      this.parcel.position.set(0, 0, 0)
    } else {
      this.scene.attach(this.parcel)
    }
  }

  private viewHalf(z: number) {
    const dist = CAMERA_Z - z
    const h = Math.tan(THREE.MathUtils.degToRad(this.camera.fov / 2)) * dist
    return { w: h * this.camera.aspect, h }
  }

  private scaleFor(heightPx: number, z: number) {
    const unitsPerPx = (this.viewHalf(z).h * 2) / Math.max(1, this.canvas.clientHeight)
    return (heightPx * unitsPerPx) / this.modelHeight
  }

  private screenToWorld(x: number, y: number, z: number) {
    const v = this.viewHalf(z)
    const nx = (x / Math.max(1, this.canvas.clientWidth)) * 2 - 1
    const ny = -((y / Math.max(1, this.canvas.clientHeight)) * 2 - 1)
    return new THREE.Vector3(nx * v.w, ny * v.h, z)
  }

  private worldToScreen(p: THREE.Vector3) {
    const v = p.clone().project(this.camera)
    return { x: ((v.x + 1) / 2) * this.canvas.clientWidth, y: ((1 - v.y) / 2) * this.canvas.clientHeight }
  }
}

/** The order: a small white voxel box with a black ribbon (Bilt black & white). */
function makeParcel() {
  const g = new THREE.Group()
  const box = new THREE.Mesh(new THREE.BoxGeometry(0.6, 0.45, 0.6), new THREE.MeshStandardMaterial({ color: 0xf4f4f2, flatShading: true }))
  const black = new THREE.MeshStandardMaterial({ color: 0x0b0b0d, flatShading: true })
  const r1 = new THREE.Mesh(new THREE.BoxGeometry(0.62, 0.47, 0.12), black)
  const r2 = new THREE.Mesh(new THREE.BoxGeometry(0.12, 0.47, 0.62), black)
  const bow = new THREE.Mesh(new THREE.BoxGeometry(0.3, 0.12, 0.12), black)
  bow.position.y = 0.29
  g.add(box, r1, r2, bow)
  return g
}

const wait = (ms: number) => new Promise((r) => setTimeout(r, ms))
