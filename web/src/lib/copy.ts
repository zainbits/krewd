/**
 * Copying from the agent's work (the app's StepCopy.kt): a step's command, its output, both as a terminal log, a
 * field's value, or every step of a run under its filter. The text always comes from what Krewd holds for the call,
 * never from what is on screen (a closed output shows only its end).
 */
import type { ToolItem } from './timeline.ts'
import { toolView, type ToolView } from './tools.ts'

/** Whole-run copies keep each step's output to its last lines, so a paste into a chat stays readable. */
export const CARD_OUTPUT_LINES = 40

/** `text`'s last `lines` lines, led by "… N earlier lines" when some were left out. */
export function tailLines(text: string, lines: number): string {
  const all = text.split('\n')
  if (all.length <= lines) return text
  return `… ${all.length - lines} earlier lines\n` + all.slice(-lines).join('\n')
}

const endLine = (t: ToolItem) => (t.exit !== undefined ? `(exit ${t.exit})` : t.status === 'failed' ? '(failed)' : null)

/** A field list as `key: value` lines. */
export const fieldsText = (view: ToolView) => view.fields.map(([k, v]) => `${k}: ${v}`).join('\n')

/** One step as a terminal log: `$ command`, what it printed, how it ended (a call that is not a command: its title and fields). */
export function stepLog(item: ToolItem, view: ToolView = toolView(item), outputLines?: number): string {
  const parts: (string | null)[] = view.command !== null
    ? ['$ ' + view.command.trim()]
    : [item.title.trim(), view.fields.length ? fieldsText(view) : null]
  if (view.output) parts.push(outputLines ? tailLines(view.output, outputLines) : view.output)
  parts.push(endLine(item))
  return parts.filter((p): p is string => !!p && p.trim() !== '').join('\n')
}

/**
 * Every step of a run, in order. `withOutput`: each as its log (output to its last CARD_OUTPUT_LINES lines), a blank
 * line between them; else one command per line, and a call that is not a command as a `# title` comment.
 */
export function runText(tools: ToolItem[], withOutput: boolean): string {
  if (withOutput) return tools.map((t) => stepLog(t, toolView(t), CARD_OUTPUT_LINES)).join('\n\n')
  return tools.map((t) => {
    const view = toolView(t)
    return view.command !== null ? view.command.trim() : '# ' + (t.title.trim().split('\n')[0] ?? '')
  }).join('\n')
}

export const lineCount = (text: string) => { const n = text.split('\n').length; return n === 1 ? '1 line' : `${n} lines` }
