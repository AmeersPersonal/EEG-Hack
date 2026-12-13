// Team colors for the demo venues' home teams (primary, secondary). Colors only: no logos or marks.

const COLORS: Record<string, [string, string]> = {
  // NBA
  'New York Knicks': ['#006BB6', '#F58426'],
  'Miami Heat': ['#98002E', '#F9A01B'],
  'Dallas Mavericks': ['#00538C', '#B8C4CA'],
  'Los Angeles Lakers': ['#552583', '#FDB927'],
  'Boston Celtics': ['#007A33', '#BA9653'],
  'Chicago Bulls': ['#CE1141', '#000000'],
  'Denver Nuggets': ['#0E2240', '#FEC524'],
  'Atlanta Hawks': ['#E03A3E', '#C1D32F'],
  // MLB
  'New York Yankees': ['#0C2340', '#C4CED3'],
  'Boston Red Sox': ['#BD3039', '#0C2340'],
  'Chicago Cubs': ['#0E3386', '#CC3433'],
  'Los Angeles Dodgers': ['#005A9C', '#EF3E42'],
  'Texas Rangers': ['#003278', '#C0111F'],
  'Atlanta Braves': ['#CE1141', '#13274F'],
  'Philadelphia Phillies': ['#E81828', '#002D72'],
  'Seattle Mariners': ['#0C2C56', '#005C5C'],
  // NFL
  'New York Giants': ['#0B2265', '#A71930'],
  'Indianapolis Colts': ['#002C5F', '#A2AAAD'],
  'Dallas Cowboys': ['#041E42', '#869397'],
  'Miami Dolphins': ['#008E97', '#FC4C02'],
  'New England Patriots': ['#002244', '#C60C30'],
  'Chicago Bears': ['#0B162A', '#C83803'],
  'Denver Broncos': ['#FB4F14', '#002244'],
  'Seattle Seahawks': ['#002244', '#69BE28'],
  // NHL
  'New York Islanders': ['#00539B', '#F47D30'],
  'Boston Bruins': ['#FFB81C', '#000000'],
  'Chicago Blackhawks': ['#CF0A2C', '#000000'],
  'Colorado Avalanche': ['#6F263D', '#236192'],
  'Florida Panthers': ['#041E42', '#C8102E'],
  'Dallas Stars': ['#006847', '#8F8F8C'],
  'Los Angeles Kings': ['#111111', '#A2AAAD'],
  'Pittsburgh Penguins': ['#000000', '#FCB514'],
  // MLS
  'New York City FC': ['#6CACE4', '#041E42'],
  'Atlanta United FC': ['#80000A', '#A29061'],
  'Seattle Sounders FC': ['#5D9741', '#236192'],
  'Los Angeles FC': ['#000000', '#C39E6D'],
  'Inter Miami CF': ['#F7B5CD', '#231F20'],
  'Austin FC': ['#00B140', '#000000'],
  'FC Cincinnati': ['#003087', '#FE5000'],
  'New England Revolution': ['#0A2240', '#CE0E2D'],
}

/** Readable text color (near-black or white) on top of a hex background. */
function textOn(hex: string): string {
  const n = parseInt(hex.slice(1), 16)
  const [r, g, b] = [(n >> 16) & 255, (n >> 8) & 255, n & 255].map((c) => {
    const s = c / 255
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4
  })
  return 0.2126 * r + 0.7152 * g + 0.0722 * b > 0.35 ? '#0a0a0a' : '#ffffff'
}

export type TeamColors = { primary: string; secondary: string; text: string }

/** The team's colors, or null for a team not in the demo data. */
export function teamColors(team?: string | null): TeamColors | null {
  const c = team ? COLORS[team] : undefined
  return c ? { primary: c[0], secondary: c[1], text: textOn(c[0]) } : null
}
