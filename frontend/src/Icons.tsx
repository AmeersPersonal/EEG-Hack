// Small outline icons for the top bar and settings (24px grid, drawn with currentColor).
const PATHS = {
  bell: 'M4 18h16M6 18a6 6 0 0 1 12 0M12 8V5.5M10 5.5h4',
  ticket: 'M3.5 8.5a2 2 0 0 0 0 3.5v0a2 2 0 0 0 0 3.5V18h17v-2.5a2 2 0 0 1 0-3.5v0a2 2 0 0 1 0-3.5V6h-17zM14 6v2M14 11v2M14 16v2',
  compass: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM15.5 8.5l-2 5-5 2 2-5z',
  bag: 'M5.5 8h13l1 12h-15zM9 8V7a3 3 0 0 1 6 0v1',
  user: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4.5 20a7.5 7.5 0 0 1 15 0',
  clock: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 7.5V12l3 2',
  sliders: 'M4 7h9M17 7h3M4 17h3M11 17h9M15 4.5v5M9 14.5v5',
  close: 'M6 6l12 12M18 6L6 18',
} as const

export type IconName = keyof typeof PATHS

export function Icon({ name, size = 20 }: { name: IconName; size?: number }) {
  return (
    <svg viewBox="0 0 24 24" width={size} height={size} aria-hidden="true" focusable="false"
      fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d={PATHS[name]} />
    </svg>
  )
}
