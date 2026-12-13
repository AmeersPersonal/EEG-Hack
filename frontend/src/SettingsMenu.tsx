import { useEffect, useRef, useState } from 'react'
import { Icon } from './Icons'
import { useSettings, type Settings, type TextSize, type Theme } from './settings'

// The only place that holds viewing preferences: bottom-right button, opens upward.

function Segment<T extends string | number | boolean>({ label, value, options, onPick }: {
  label: string
  value: T
  options: { value: T; text: string; hint?: string }[]
  onPick: (v: T) => void
}) {
  return (
    <div className="set-group" role="group" aria-label={label}>
      <span className="set-label">{label}</span>
      <div className="seg">
        {options.map((o) => (
          <button type="button" key={String(o.value)} aria-pressed={o.value === value} className={o.value === value ? 'on' : ''}
            title={o.hint} onClick={() => onPick(o.value)}>{o.text}</button>
        ))}
      </div>
    </div>
  )
}

export default function SettingsMenu() {
  const { settings, update } = useSettings()
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const gear = useRef<HTMLButtonElement>(null)
  const opened = useRef(false)

  useEffect(() => {
    if (!open) {
      if (opened.current) { opened.current = false; gear.current?.focus() }
      return
    }
    opened.current = true
    box.current?.querySelector<HTMLElement>('.seg button')?.focus()
    const onDown = (e: PointerEvent) => { if (!box.current?.contains(e.target as Node)) setOpen(false) }
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false) }
    document.addEventListener('pointerdown', onDown)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('pointerdown', onDown)
      document.removeEventListener('keydown', onKey)
    }
  }, [open])

  const set = <K extends keyof Settings>(k: K) => (v: Settings[K]) => update({ [k]: v } as Partial<Settings>)

  return (
    <div className="settings" ref={box}>
      {open && (
        <div className="settings-panel pop" role="dialog" aria-label="Settings">
          <div className="settings-head">
            <h2>Settings</h2>
            <button type="button" className="icon-btn" aria-label="Close settings" onClick={() => setOpen(false)}><Icon name="close" size={18} /></button>
          </div>
          <Segment<boolean> label="Concierge view" value={settings.chatMode} onPick={set('chatMode')}
            options={[{ value: false, text: 'Guided', hint: 'The pigeon asks one thing at a time' }, { value: true, text: 'Chat', hint: 'A classic message thread' }]} />
          <p className="set-hint">{settings.chatMode ? 'A plain message thread on the home page.' : 'The pigeon asks one thing at a time, then lays out a plan.'}</p>
          <Segment<Theme> label="Colour" value={settings.theme} onPick={set('theme')}
            options={[{ value: 'light', text: 'Light' }, { value: 'dark', text: 'Dark' }, { value: 'auto', text: 'Auto', hint: 'Follow your system' }]} />
          <Segment<TextSize> label="Text size" value={settings.textSize} onPick={set('textSize')}
            options={[{ value: 0, text: 'Normal' }, { value: 1, text: 'Large' }, { value: 2, text: 'Larger' }]} />
          <Segment<boolean> label="Motion" value={settings.reduceMotion} onPick={set('reduceMotion')}
            options={[{ value: false, text: 'Full' }, { value: true, text: 'Reduced', hint: 'No sliding cards, calmer pigeon' }]} />
          <Segment<boolean> label="Data sources" value={settings.showSources} onPick={set('showSources')}
            options={[{ value: false, text: 'Hidden' }, { value: true, text: 'Shown', hint: 'Label what is simulated (LAVA demo data) and what is live (Bilt)' }]} />
          <p className="set-hint">{settings.showSources ? 'Simulated items are labeled. Live Bilt data is always labeled Live.' : 'Only live Bilt data is labeled. Turn on to point out what is simulated.'}</p>
          <Segment<boolean> label="Developer mode" value={settings.devMode} onPick={set('devMode')}
            options={[{ value: false, text: 'Off' }, { value: true, text: 'On', hint: 'Tier preview and member-since date' }]} />
        </div>
      )}
      <button type="button" ref={gear} className="settings-btn" aria-expanded={open} aria-label="Settings" title="Settings" onClick={() => setOpen((o) => !o)}>
        <Icon name="sliders" size={22} />
      </button>
    </div>
  )
}
