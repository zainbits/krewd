/**
 * Margin notes (the app's MarginNotes.kt): the owner's replies to single parts of an agent's reply, like comments on a
 * document. Every top-level part of a finished reply (a paragraph, a heading, one item of a list, a code block, a
 * table, a quote) carries its id (Markdown.tsx, `data-part`), and so does each item of a nested list and each body
 * row of a table, inside the part around it (whose head, the item's own lines or the table's head, notes all of it).
 * The pictures and files it handed back are parts too, `f<i>`, under or inside the reply: they carry their own note
 * button (Pictures.tsx, NoteHere) and what a note on them quotes (`data-quote`).
 * Hover a part and click the note button in its margin to note all of it, or select words in a reply and click Note
 * to quote just those. Each note gets a number, shows on its part, and waits in the tray inside the composer with a
 * field for what to say about it, which takes files at its caret like the composer's own text. They go with the next
 * message, where the sent quote cards jump back to their part.
 */
import { useContext, useEffect, useMemo, useRef, useState, type RefObject } from 'react'
import { NotePencil, X } from '@phosphor-icons/react'
import type { Note } from '../lib/timeline'
import { store } from '../lib/store'
import { isTouch } from '../lib/device'
import { IconButton } from './kit'
import { ComposerFiles } from './Composer'
import { RefInput, type RefInputHandle } from './RefInput'

const REPLY = '[data-item]'
const PART = '[data-part]'

/** The part's ref (`<item key>#<part id>`), or null outside a finished reply. */
function refOf(el: Element | null): { ref: string; part: HTMLElement } | null {
  const part = el?.closest<HTMLElement>(PART)
  const reply = part?.closest<HTMLElement>(REPLY)
  if (!part || !reply) return null
  return { ref: `${reply.dataset.item}#${part.dataset.part}`, part }
}

const cells = (tr: Element | null | undefined) => (tr ? [...tr.children].map((c) => (c as HTMLElement).innerText.trim()) : [])

/** The text of a part as the agent wrote it, near enough: what is shown, without the code block's buttons. */
function plainOf(part: HTMLElement): string {
  if (part.dataset.quote) return part.dataset.quote
  // A table or one of its rows, as Markdown with the table's head line, so the quote says which column is which.
  const table = part.tagName === 'TR' ? part.closest('table') : part.querySelector('table')
  if (table) {
    const head = cells(table.querySelector('thead tr'))
    const rows = (part.tagName === 'TR' ? [part] : [...table.querySelectorAll('tbody tr')]).map(cells)
    return (head.length ? [head, head.map(() => '---'), ...rows] : rows).map((r) => `| ${r.join(' | ')} |`).join('\n')
  }
  const code = part.querySelector('pre code, pre')
  if (code) return (code.textContent ?? '').trim()
  // Without the words on the previews among its lines.
  part.classList.add('quoting')
  const words = part.innerText.trim()
  part.classList.remove('quoting')
  return words
}

/** A quote as shown in the tray and on sent notes: a quoted table's rows as `cell · cell`, one row per line, and a
 *  picture or file (lib/handed, fileQuote) by its name. */
export function shownQuote(quote: string): string {
  const file = /^(Picture|File) (.+?): \/.+$/.exec(quote)
  if (file) return `${file[1]} · ${file[2]}`
  const lines = quote.split('\n')
  if (!lines.every((l) => /^\|.*\|$/.test(l.trim()))) return quote
  return lines
    .filter((l) => !/^\|[\s|:-]*\|$/.test(l.trim()))
    .map((l) => l.trim().slice(1, -1).split('|').map((c) => c.trim()).join(' · '))
    .join('\n')
}

/** Scrolls to the part a sent note quotes and lights it for a moment. */
export function jumpToPart(ref: string) {
  const [item, part] = ref.split('#')
  const el = document.querySelector<HTMLElement>(`[data-item="${CSS.escape(item)}"] [data-part="${CSS.escape(part ?? '')}"]`)
  if (!el) return store.toast('That part is no longer in this chat')
  el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  el.classList.remove('note-flash')
  void el.offsetWidth
  el.classList.add('note-flash')
  setTimeout(() => el.classList.remove('note-flash'), 1600)
}

/** The note whose field should take the keyboard next (one just added); the tray may only now appear for it. */
let focusNext: number | null = null
const noteAdded = (index: number) => { focusNext = index; window.dispatchEvent(new Event('krewd-note-added')) }

/**
 * The note buttons over the chat: one in the margin of the part under the pointer, one by selected words. Drawn inside
 * the timeline's column (which is position: relative), from the parts' own boxes.
 */
export function NoteLayer({ noteKey: chatId, column, notes }: { noteKey: string; column: RefObject<HTMLDivElement | null>; notes: Note[] }) {
  const [hover, setHover] = useState<{ ref: string; top: number; part: HTMLElement } | null>(null)
  const [picked, setPicked] = useState<{ ref: string | null; quote: string; top: number; left: number } | null>(null)
  const button = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    const box = column.current
    if (!box) return
    // The pointer's way to the margin button (the "safe triangle" of menus): from where it last was on the noted part
    // to the button's far edge. While it moves inside that triangle the button stays, even over other parts on the
    // way; anywhere else the button follows the part under the pointer at once. If it rests in the triangle (no
    // longer heading for the button), the part under it takes over after a moment.
    let current: string | null = null
    let anchor: { x: number; y: number } | null = null
    let rest: number | undefined
    const inside = (p: { x: number; y: number }, a: { x: number; y: number }, b: { x: number; y: number }, c: { x: number; y: number }) => {
      const side = (p1: typeof p, p2: typeof p, p3: typeof p) => (p1.x - p3.x) * (p2.y - p3.y) - (p2.x - p3.x) * (p1.y - p3.y)
      const d1 = side(p, a, b), d2 = side(p, b, c), d3 = side(p, c, a)
      return !((d1 < 0 || d2 < 0 || d3 < 0) && (d1 > 0 || d2 > 0 || d3 > 0))
    }
    const heading = (p: { x: number; y: number }) => {
      const b = button.current?.getBoundingClientRect()
      if (!b || !anchor) return false
      return inside(p, anchor, { x: b.left - 4, y: b.top - 8 }, { x: b.left - 4, y: b.bottom + 8 })
    }
    const show = (target: Element) => {
      const at = box.contains(target) ? refOf(target) : null
      current = at?.ref ?? null
      if (!at || at.part.dataset.quote) return setHover(null) // a picture or file has its own button
      const top = at.part.getBoundingClientRect().top - box.getBoundingClientRect().top
      setHover((h) => (h?.ref === at.ref && Math.abs(h.top - top) < 1 ? h : { ref: at.ref, top, part: at.part }))
    }
    const move = (e: MouseEvent) => {
      window.clearTimeout(rest)
      const target = e.target as Element
      const p = { x: e.clientX, y: e.clientY }
      if (target.closest?.('.note-btn.margin')) return
      const at = box.contains(target) ? refOf(target) : null
      if (current && at?.ref === current) { anchor = p; return }
      if (current && heading(p)) {
        rest = window.setTimeout(() => show(target), 250)
        return
      }
      anchor = at ? p : null
      show(target)
    }
    const select = () => {
      const sel = window.getSelection()
      if (!sel || sel.isCollapsed || !sel.rangeCount) return setPicked(null)
      const range = sel.getRangeAt(0)
      const start = range.startContainer instanceof Element ? range.startContainer : range.startContainer.parentElement
      const end = range.endContainer instanceof Element ? range.endContainer : range.endContainer.parentElement
      const reply = start?.closest(REPLY)
      const quote = sel.toString().trim()
      if (!reply || reply !== end?.closest(REPLY) || !box.contains(reply) || !quote) return setPicked(null)
      const a = refOf(start)
      const b = refOf(end)
      const rect = range.getBoundingClientRect()
      const outer = box.getBoundingClientRect()
      setPicked({
        // Words inside one part point at it; words across parts point at the reply's first of them.
        ref: a?.ref ?? b?.ref ?? null,
        quote,
        top: rect.bottom - outer.top + (isTouch() ? 30 : 6), // clear of the selection's handles
        left: Math.min(Math.max(0, rect.right - outer.left - 40), outer.width - 90),
      })
    }
    // A finger has no hover: its made-up mousemove would only show a button nobody can reach. Words are selected instead.
    if (!isTouch()) document.addEventListener('mousemove', move, { passive: true })
    document.addEventListener('selectionchange', select)
    return () => {
      document.removeEventListener('mousemove', move)
      document.removeEventListener('selectionchange', select)
      window.clearTimeout(rest)
    }
  }, [column])

  const add = (quote: string, ref: string | null) => {
    const n = store.addNote(chatId, quote, ref)
    if (n) noteAdded(n - 1)
  }
  const addRef = useRef(add)
  addRef.current = add
  useEffect(() => {
    const box = column.current
    const click = (e: MouseEvent) => {
      const at = (e.target as Element).closest('.note-here') && refOf(e.target as Element)
      if (at) addRef.current(plainOf(at.part), at.ref)
    }
    box?.addEventListener('click', click)
    return () => box?.removeEventListener('click', click)
  }, [column])
  const marks = useMemo(() => {
    const byRef = new Map<string, number[]>()
    notes.forEach((n, i) => { if (n.ref) byRef.set(n.ref, [...(byRef.get(n.ref) ?? []), i + 1]) })
    return byRef
  }, [notes])
  const css = useMemo(() => [...marks].map(([ref, nums]) => {
    const [item, part] = ref.split('#')
    const reply = `[data-item="${CSS.escape(item)}"]`
    const at = `[data-part="${CSS.escape(part ?? '')}"]`
    const tint = 'color-mix(in srgb,var(--primary) 9%,transparent)'
    const badge = `content:"${nums.join(' ')}";min-width:20px;height:20px;padding:0 5px;border-radius:10px;` +
      'background:var(--primary);color:var(--on-primary);font:600 11.5px/20px var(--font, inherit);text-align:center;box-sizing:border-box'
    // A picture or file: a ring around it and its number on the corner.
    if (part?.startsWith('f')) {
      return `${reply} ${at}{outline:2px solid var(--primary);outline-offset:2px}${reply} ${at} .note-here{display:none}` +
        `${reply} ${at}::before{${badge};position:absolute;left:-8px;top:-8px;z-index:2}`
    }
    // A table row cannot show a number outside the table (it scrolls sideways), so its number starts the row.
    return `${reply} ${at}:not(tr){background:${tint};border-radius:8px;box-shadow:-10px 0 0 ${tint}}` +
      `${reply} ${at}:not(tr)::before{${badge};position:absolute;left:-34px;margin-top:2px}` +
      `${reply} tr${at}{background:color-mix(in srgb,var(--primary) 14%,transparent)}` +
      `${reply} tr${at}>:first-child::before{${badge};display:inline-block;margin-right:6px;vertical-align:1px}`
  }).join('\n'), [marks])

  const noted = hover ? marks.get(hover.ref) : undefined
  return (
    <>
      {css && <style>{css}</style>}
      {hover && !noted && (
        <button ref={button} className="note-btn margin" style={{ top: hover.top }} title="Note this part (it goes with your next message)"
          onMouseDown={(e) => e.preventDefault()}
          onClick={() => { add(plainOf(hover.part), hover.ref); setHover(null) }}>
          <NotePencil weight="bold" />
        </button>
      )}
      {picked && (
        <button className="note-btn words" style={{ top: picked.top, left: picked.left }}
          onMouseDown={(e) => e.preventDefault()}
          // At the press, not the click: on an iPhone the tap clears the selection (and this button) before its click.
          onPointerDown={(e) => { e.preventDefault(); add(picked.quote, picked.ref); window.getSelection()?.removeAllRanges(); setPicked(null) }}>
          <NotePencil weight="bold" /> Note
        </button>
      )}
    </>
  )
}

/** A note's own key: one part is noted once (store.addNote), and it stays the same when another note goes. */
const noteKey = (n: Note) => `${n.ref ?? ''}\n${n.quote}`

/** The chat's notes waiting for the next message, inside the composer: the quote, a field for the note, and remove. */
export function NoteTray({ chatId, notes, label = 'sent with your next message' }: { chatId: string; notes: Note[]; label?: string }) {
  const fields = useRef(new Map<string, RefInputHandle>())
  const composer = useContext(ComposerFiles)
  useEffect(() => {
    const focus = () => setTimeout(() => {
      const note = focusNext !== null ? notes[focusNext] : undefined
      const field = note && fields.current.get(noteKey(note))
      if (field) { field.focus(); focusNext = null }
    }, 0)
    focus()
    window.addEventListener('krewd-note-added', focus)
    return () => window.removeEventListener('krewd-note-added', focus)
  }, [notes])
  if (!notes.length) return null
  return (
    <div className="note-tray">
      <div className="queue-head"><NotePencil /> {notes.length === 1 ? '1 note' : `${notes.length} notes`} · {label}</div>
      {notes.map((n, i) => (
        <div key={noteKey(n)} className="note-row">
          <button className="note-num" title={n.ref ? 'Show where it is' : undefined} onClick={() => n.ref && jumpToPart(n.ref)}>{i + 1}</button>
          <div className="grow col min0">
            <div className="note-quote two-lines" title={shownQuote(n.quote)}>{shownQuote(n.quote)}</div>
            <RefInput
              ref={(el) => { if (el) fields.current.set(noteKey(n), el); else fields.current.delete(noteKey(n)) }}
              className="note-field" label={`Note ${i + 1}`} placeholder="Your note on this (optional)" value={n.note ?? ''}
              onChange={(text) => store.setNoteText(chatId, i, text)}
              onFocus={() => composer?.focused(() => fields.current.get(noteKey(n)) ?? null)}
              onFiles={(files) => composer?.addFiles(files, fields.current.get(noteKey(n)) ?? null)}
              renderRef={(kind, key) => composer?.renderRef(kind, key, () => store.setNoteText(chatId, i, (n.note ?? '').split(`[[${kind}:${key}]]`).join('')))}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); composer?.focusText() }
              }}
            />
          </div>
          <IconButton size="s" label="Remove the note" onClick={() => store.removeNote(chatId, i)}><X /></IconButton>
        </div>
      ))}
    </div>
  )
}
