/** How the settings an agent advertises are sorted into controls (ui/AgentOptions.tsx). Nothing here knows a model's name. */
import type { ConfigChoice, ConfigOption, ModeInfo } from './models'

const ON = new Set(['on', 'enabled', 'yes', 'true'])
const OFF = new Set(['off', 'disabled', 'no', 'false', 'default', 'standard'])
const says = (c: ConfigChoice, words: Set<string>) => words.has(c.name.toLowerCase()) || words.has(c.value.toLowerCase())

/** A setting with two choices, as a switch: what it says when on and when off. Without a plain "off" the first choice is. */
export function toggleOf(o: ConfigOption): { on: ConfigChoice; off: ConfigChoice } | null {
  if (o.options.length !== 2) return null
  const off = o.options.find((c) => says(c, OFF)) ?? o.options.find((c) => !says(c, ON)) ?? o.options[0]
  return { off, on: o.options.find((c) => c !== off)! }
}

const VERSION = /\d+(?:\.\d+)*/
const versionOf = (name: string) => VERSION.exec(name)?.[0].split('.').map(Number)
const isLess = (a: number[], b: number[]) => {
  for (let i = 0; i < Math.max(a.length, b.length); i++) if ((a[i] ?? 0) !== (b[i] ?? 0)) return (a[i] ?? 0) < (b[i] ?? 0)
  return false
}

/** The models in the agent's order, without those the list also has in a newer version ("Opus 5.5" next to "Opus 5.6"). */
export function splitModels(choices: ConfigChoice[]): { current: ConfigChoice[]; older: ConfigChoice[] } {
  const familyOf = (c: ConfigChoice) => c.name.replace(VERSION, '').replace(/\s+/g, ' ').trim().toLowerCase()
  const newest = new Map<string, number[]>()
  for (const c of choices) {
    const v = versionOf(c.name), best = newest.get(familyOf(c))
    if (v && (!best || isLess(best, v))) newest.set(familyOf(c), v)
  }
  const isOlder = (c: ConfigChoice) => { const v = versionOf(c.name); return !!v && isLess(v, newest.get(familyOf(c))!) }
  return { current: choices.filter((c) => !isOlder(c)), older: choices.filter(isOlder) }
}

/** The id of [withModes]' own option: the picks of it are the session's mode, not one of its config options. */
export const LEGACY_MODE = 'krewd:mode'

/** The options, with the older ACP modes list as one of them for an agent that has only that. */
export function withModes(options: ConfigOption[], modes: ModeInfo[] | undefined, current: string | null | undefined): ConfigOption[] {
  if (!modes?.length || options.some((o) => o.category === 'mode')) return options
  return [...options, { id: LEGACY_MODE, name: 'Mode', category: 'mode', current, options: modes.map((m) => ({ value: m.id, name: m.name, description: m.description })) }]
}
