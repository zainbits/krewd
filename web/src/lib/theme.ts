/**
 * Colours: the phone's own Material You scheme when the app has shared it (pref `theme_scheme`, both light and dark,
 * from the wallpaper), else one of five seeds built into a Material 3 scheme here. Light or dark follows the system
 * unless picked. The choice is this browser's own (localStorage); the phone's scheme comes from the server.
 */
import { Hct, MaterialDynamicColors as M, SchemeTonalSpot, hexFromArgb, argbFromHex } from '@material/material-color-utilities'

export const SEEDS = [
  { id: 'mint', name: 'Mint', hex: '#2e9e7e' },
  { id: 'ocean', name: 'Ocean', hex: '#3f6fe0' },
  { id: 'coral', name: 'Coral', hex: '#e0664a' },
  { id: 'amber', name: 'Amber', hex: '#c98a12' },
  { id: 'violet', name: 'Violet', hex: '#7a5bd6' },
] as const

export type ThemeChoice = 'phone' | (typeof SEEDS)[number]['id']
export type ModeChoice = 'system' | 'light' | 'dark'

const ROLES = {
  primary: M.primary, 'on-primary': M.onPrimary, 'primary-container': M.primaryContainer, 'on-primary-container': M.onPrimaryContainer,
  secondary: M.secondary, 'on-secondary': M.onSecondary, 'secondary-container': M.secondaryContainer, 'on-secondary-container': M.onSecondaryContainer,
  tertiary: M.tertiary, 'on-tertiary': M.onTertiary, 'tertiary-container': M.tertiaryContainer, 'on-tertiary-container': M.onTertiaryContainer,
  error: M.error, 'on-error': M.onError, 'error-container': M.errorContainer, 'on-error-container': M.onErrorContainer,
  surface: M.surface, 'on-surface': M.onSurface, 'on-surface-variant': M.onSurfaceVariant,
  'surface-container-lowest': M.surfaceContainerLowest, 'surface-container-low': M.surfaceContainerLow,
  'surface-container': M.surfaceContainer, 'surface-container-high': M.surfaceContainerHigh, 'surface-container-highest': M.surfaceContainerHighest,
  outline: M.outline, 'outline-variant': M.outlineVariant, 'inverse-surface': M.inverseSurface, 'inverse-on-surface': M.inverseOnSurface,
  'inverse-primary': M.inversePrimary, scrim: M.scrim,
} as const

export type Role = keyof typeof ROLES
export type Scheme = Partial<Record<Role, string>>

/** The amber of "needs you" and the green of "online": not in the wallpaper palette (the app's KrewdColors). */
const KREWD = {
  dark: { needs: '#ffcb6b', 'on-needs': '#2a2008', 'needs-container': '#3d3013', ok: '#7ee2a8' },
  light: { needs: '#e9a426', 'on-needs': '#2a1c00', 'needs-container': '#ffe7b8', ok: '#1e9e5a' },
}

export function schemeFromSeed(hex: string, dark: boolean): Scheme {
  const s = new SchemeTonalSpot(Hct.fromInt(argbFromHex(hex)), dark, 0)
  const out: Scheme = {}
  for (const [role, color] of Object.entries(ROLES)) out[role as Role] = hexFromArgb(color.getArgb(s))
  return out
}

/** The phone's shared scheme for this mode, if it has every role we need (a newer app may send more). */
export function phoneScheme(pref: any, dark: boolean): Scheme | null {
  const s = pref?.[dark ? 'dark' : 'light']
  if (!s || typeof s !== 'object') return null
  const out: Scheme = {}
  for (const role of Object.keys(ROLES) as Role[]) {
    const v = s[role]
    if (typeof v !== 'string' || !/^#[0-9a-f]{6}$/i.test(v)) return null
    out[role] = v
  }
  return out
}

export const readChoice = (): { theme: ThemeChoice; mode: ModeChoice } => {
  try {
    const v = JSON.parse(localStorage.getItem('krewd.theme') ?? '{}')
    return { theme: v.theme ?? 'phone', mode: v.mode ?? 'system' }
  } catch {
    return { theme: 'phone', mode: 'system' }
  }
}

export const saveChoice = (c: { theme: ThemeChoice; mode: ModeChoice }) => localStorage.setItem('krewd.theme', JSON.stringify(c))

export function isDark(mode: ModeChoice) {
  return mode === 'dark' || (mode === 'system' && matchMedia('(prefers-color-scheme: dark)').matches)
}

/** Puts the scheme on the page as CSS variables (--primary, --surface-container, ...). Returns what was used. */
export function applyTheme(choice: { theme: ThemeChoice; mode: ModeChoice }, phonePref: any): 'phone' | 'seed' {
  const dark = isDark(choice.mode)
  const fromPhone = choice.theme === 'phone' ? phoneScheme(phonePref, dark) : null
  const seed = SEEDS.find((s) => s.id === choice.theme) ?? SEEDS[0]
  const scheme = fromPhone ?? schemeFromSeed(seed.hex, dark)
  const root = document.documentElement
  for (const [role, value] of Object.entries(scheme)) root.style.setProperty(`--${role}`, value!)
  for (const [role, value] of Object.entries(KREWD[dark ? 'dark' : 'light'])) root.style.setProperty(`--${role}`, value)
  root.dataset.mode = dark ? 'dark' : 'light'
  root.style.colorScheme = dark ? 'dark' : 'light'
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', scheme.surface ?? '#000')
  return fromPhone ? 'phone' : 'seed'
}
