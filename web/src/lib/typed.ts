/**
 * The owner's own messages as Markdown. People type into a box, not a document, so what they typed stays as they see
 * it there: every line break is one, a line's indent is kept, and a line under a list or a quote is not pulled into
 * it. [typedMarkdown] prepares the text, [remarkTyped] finishes the parsed tree. The phone's ui/TypedText.kt has the
 * same rules and test cases: change both.
 */
import { segments } from './refs.ts'

const NBSP = '\u00a0'
const FENCE = /^(?:(`{3,})[^`]*|(~{3,}).*)$/
const MARKER = /^(?:[-*+]|\d{1,9}[.)])(?:\s|$)/
const DEFINITION = /^((?:\s|>|[-*+]\s|\d{1,9}[.)]\s)*)(\[[^\]]+\]:)/

export function typedMarkdown(text: string): string {
  const lines = text.replace(/\r\n?/g, '\n').split('\n')
  const out: string[] = []
  let fence: string | null = null
  let list = false // inside a list, blank lines included
  let shift = 0 // how far the list was indented as a whole
  let before: 'none' | 'text' | 'list' | 'quote' = 'none' // the line above, when nothing blank is between
  lines.forEach((line, i) => {
    let rest = line.trimStart()
    if (fence !== null) {
      out.push(line)
      if (rest.startsWith(fence) && !rest.trim().replaceAll(fence[0], '')) { fence = null; before = 'none' }
      return
    }
    if (!rest) { out.push(''); before = 'none'; return }
    let indent = line.slice(0, line.length - rest.length).replaceAll('\t', '    ')
    if (list) indent = indent.slice(Math.min(shift, indent.length))
    const opened = FENCE.exec(rest)
    if (opened) {
      fence = opened[1] ?? opened[2]
      if (!indent) list = false
      out.push((list ? indent : '') + rest)
      return
    }
    // A link's definition would vanish, and a backslash at a line's end would be eaten.
    rest = rest.replace(DEFINITION, '$1\\$2')
    if (i < lines.length - 1 && /\\*$/.exec(rest)![0].length % 2) rest += '\\'
    if (/^#+\s*$/.test(rest)) rest = `\\${rest}`
    const gap = () => { if (before !== 'none') out.push('') }
    if (/^(?:=+|-+)\s*$/.test(rest) && before !== 'none') {
      gap() // a rule under a line, not a heading made of that line
      out.push(rest.trim() === '-' ? '\\-' : rest)
      if (!indent) list = false
      before = 'text'
    } else if (MARKER.test(rest)) {
      if (!list) { shift = indent.length; indent = '' }
      if (before === 'text' && !indent) gap()
      out.push(indent + rest)
      list = true
      before = 'list'
    } else if (rest.startsWith('>')) {
      if (!indent) list = false
      out.push((list ? indent : '') + rest)
      before = 'quote'
    } else {
      if (before === 'quote' || (before === 'list' && !indent)) gap()
      if (!indent) list = false
      out.push((list ? indent : /^(\||#{1,6}\s)/.test(rest) ? '' : NBSP.repeat(indent.length)) + rest)
      before = 'text'
    }
  })
  return out.join('\n')
}

/** A line's kept indent. Two spans deep: the Markdown renderer trims a line's first text. */
const indentNode = (n: number) => {
  const span = (children: any[]) => ({ type: 'typed', data: { hName: 'span', hProperties: { className: ['indent'] } }, children })
  return span([span([{ type: 'text', value: ' '.repeat(n) }])])
}
const refNode = (ref: string) => ({ type: 'typed', data: { hName: 'span', hProperties: { dataRef: ref } }, children: [] })

function inline(value: string): any[] {
  const out: any[] = []
  value.split('\n').forEach((line, i) => {
    if (i) out.push({ type: 'break' })
    const indent = /^\u00a0*/.exec(line)![0].length
    if (indent) out.push(indentNode(indent))
    for (const seg of segments(line.slice(indent))) {
      if ('text' in seg) out.push({ type: 'text', value: seg.text })
      else out.push(refNode(`${seg.kind}:${seg.n}`))
    }
  })
  return out
}

const PHRASING = new Set(['paragraph', 'heading', 'tableCell', 'emphasis', 'strong', 'delete', 'link'])

/**
 * Line breaks, indents, and the files and chats placed in the text (`<span data-ref="file:0">`). A ref inside code
 * reads as its name ([nameOf]) and shows after the code. HTML is text.
 */
export function remarkTyped({ nameOf }: { nameOf: (kind: 'file' | 'chat', n: number) => string }) {
  const code = (node: any): any[] => {
    const refs: any[] = []
    node.value = segments(String(node.value).replace(/^\u00a0+/gm, (m) => ' '.repeat(m.length))).map((s) => {
      if ('text' in s) return s.text
      refs.push(refNode(`${s.kind}:${s.n}`))
      return nameOf(s.kind, s.n)
    }).join('')
    return refs
  }
  const walk = (parent: any) => {
    parent.children = parent.children.flatMap((node: any) => {
      if (node.type === 'text') return inline(node.value)
      if (node.type === 'html') return PHRASING.has(parent.type) ? inline(node.value) : [{ type: 'paragraph', children: inline(node.value) }]
      if (node.type === 'inlineCode') return [node, ...code(node)]
      if (node.type === 'code') {
        const refs = code(node)
        return refs.length ? [node, { type: 'paragraph', children: refs }] : [node]
      }
      if (node.children) walk(node)
      return [node]
    })
  }
  return (tree: any) => { walk(tree) }
}
