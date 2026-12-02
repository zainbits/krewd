/** What a tool call shows (the app's ToolCard.kt): a shell command with its console output, or labelled fields. */

export interface ToolView { label: string; glyph: string; command: string | null; description: string | null; fields: [string, string][]; output: string | null }

const FENCE = /^```[\w+-]*\n([\s\S]*?)\n?```\s*$/

/** Output the agent wrapped in a ```console fence is shown as plain console text. */
export function unfence(text: string): string {
  const t = text.replace(/^[\r\n]+|[\r\n]+$/g, '')
  const m = FENCE.exec(t)
  return (m ? m[1] : t).trimEnd()
}

const display = (v: unknown): string => {
  if (v === null || v === undefined) return ''
  if (Array.isArray(v)) return v.map(String).join(' ')
  if (typeof v === 'string') return v
  return typeof v === 'object' ? JSON.stringify(v, null, 2) : String(v)
}

export function toolView(item: { title: string; kind?: string; input?: string | null; output?: string | null }): ToolView {
  let json: Record<string, unknown> | null = null
  try {
    const parsed = item.input ? JSON.parse(item.input) : null
    json = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null
  } catch { /* not JSON */ }
  const kind = item.kind
  const cmd = json ? display(json.command) : ''
  const command = (cmd && (kind === 'execute' || !kind || kind === 'other') ? cmd : null) ?? (kind === 'execute' && !json ? item.title : null)
  const shell = command !== null || kind === 'execute'
  const [label, glyph] = shell ? ['Shell', '>_'] : kind === 'read' ? ['Read', '≡'] : kind === 'edit' || kind === 'delete' || kind === 'move' ? ['Edit', '✎']
    : kind === 'search' ? ['Search', '⌕'] : kind === 'fetch' ? ['Web', '↗'] : kind === 'think' ? ['Think', '…'] : ['Tool', '·']
  const hidden = new Set(['command', 'description', 'timeout'])
  const fields: [string, string][] = json
    ? Object.entries(json).filter(([k]) => !shell || !hidden.has(k)).map(([k, v]) => [k, display(v)] as [string, string]).filter(([, v]) => v.trim() !== '')
    : shell || !item.input ? [] : [['input', item.input]]
  const out = item.output ? unfence(item.output) : ''
  return {
    label, glyph,
    command: shell ? command ?? item.title : null,
    description: json && display(json.description).trim() ? display(json.description) : null,
    fields,
    output: out.trim() ? out : null,
  }
}
