/**
 * The text box of the composer and of a margin note, with chats, files and pictures inside the text (the app's composer field): an editable
 * box (plain text only) whose value is the draft's text, each `[[file:KEY]]` / `[[chat:ID]]` in it shown as a chip
 * or picture in the line ([renderRef], drawn by React into a slot the editing cannot touch). Backspace takes a chip
 * out like a letter. Line breaks are plain `\n`; the box grows with its text up to the limit its styles set, then only
 * the text scrolls, under a soft edge (`data-above`, `data-below`) and, on phones, with a thin bar that stays.
 */
import { forwardRef, useEffect, useImperativeHandle, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { draftParts, draftRef } from '../lib/refs'

export interface RefInputHandle {
  focus(): void
  /** The text before the caret, refs included (for @ and / suggestions). */
  before(): string
  /** Puts a ref at the caret (or where the caret last was in the box, or the end), replacing the [replace]
   *  characters before it (the typed `@name`), and a space after it. */
  insertRef(kind: 'file' | 'chat', key: string, replace?: number): void
  /** Replaces the [replace] characters before the caret with [text]. */
  insertText(text: string, replace?: number): void
  /** Scrolls the text so that the caret can be seen (the box changed its size). */
  reveal(): void
}

const slotOf = (kind: string, key: string) => {
  const s = document.createElement('span')
  s.contentEditable = 'false'
  s.className = 'ref-slot'
  s.dataset.ref = `${kind}:${key}`
  return s
}

/** The box's content as draft text: text as it is, each slot as its ref, <br> and blocks as line breaks. */
function serialize(root: Node): string {
  let out = ''
  const walk = (node: Node) => {
    node.childNodes.forEach((n, i) => {
      if (n.nodeType === Node.TEXT_NODE) { out += (n.nodeValue ?? '').replace(/​/g, ''); return }
      if (!(n instanceof HTMLElement)) return
      if (n.dataset.ref) { out += `[[${n.dataset.ref}]]`; return }
      if (n.tagName === 'BR') {
        // Chrome's placeholder <br> closing a box or line that ends in a break is not a line of its own.
        if (!(i === node.childNodes.length - 1 && (out === '' || out.endsWith('\n')))) out += '\n'
        return
      }
      const block = n.tagName === 'DIV' || n.tagName === 'P'
      if (block && out && !out.endsWith('\n')) out += '\n'
      walk(n)
    })
  }
  walk(root)
  return out
}

export const RefInput = forwardRef<RefInputHandle, {
  value: string
  onChange: (text: string) => void
  placeholder: string
  renderRef: (kind: 'file' | 'chat', key: string) => ReactNode
  onKeyDown?: (e: React.KeyboardEvent<HTMLDivElement>) => void
  /** The caret may have moved: a key let go ([key]) or a click (no key). */
  onCaret?: (key?: string) => void
  /** Files pasted or dropped into the box: they go in here, whichever box had the caret. */
  onFiles?: (files: FileList) => void
  onFocus?: () => void
  className?: string
  label?: string
  /** How many lines the text takes, each time that changes. */
  onLines?: (lines: number) => void
}>(function RefInput(props, handle) {
  const box = useRef<HTMLDivElement>(null)
  /** The text the box shows now: a new value from outside (a draft loaded, sent, a ref removed) rebuilds it. */
  const shown = useRef<string | null>(null)
  const lastRange = useRef<Range | null>(null)
  const [slots, setSlots] = useState<HTMLElement[]>([])

  const frame = useRef<HTMLDivElement>(null)
  const lines = useRef(0)
  /** After typing, scrolling or a new size: how long the text is, and where in it the box is. */
  const measure = () => {
    const el = box.current
    if (!el || !frame.current || !el.clientHeight) return // hidden
    const { clientHeight: seen, scrollHeight: all, scrollTop: at } = el
    const more = all - seen > 1
    frame.current.toggleAttribute('data-above', more && at > 2)
    frame.current.toggleAttribute('data-below', more && all - seen - at > 2)
    frame.current.style.setProperty('--thumb', more ? `${Math.max(24, seen * seen / all)}px` : '0px')
    frame.current.style.setProperty('--thumb-at', more ? String(at / (all - seen)) : '0')
    if (!props.onLines) return
    const css = getComputedStyle(el)
    const now = Math.round((all - parseFloat(css.paddingTop) - parseFloat(css.paddingBottom)) / parseFloat(css.lineHeight))
    if (now !== lines.current) { lines.current = now; props.onLines(now) }
  }
  const measured = useRef(measure)
  const typed = useRef(false)
  measured.current = measure
  useLayoutEffect(() => {
    if (typed.current) { typed.current = false; reveal() } // the browser does it for a key, not for every long insert
    measured.current()
  }, [props.value]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    const watch = new ResizeObserver(() => measured.current())
    watch.observe(box.current!)
    return () => watch.disconnect()
  }, [])

  const refresh = () => setSlots(Array.from(box.current?.querySelectorAll<HTMLElement>('[data-ref]') ?? []))
  const changed = () => {
    const text = serialize(box.current!)
    shown.current = text
    typed.current = true
    refresh()
    props.onChange(text)
  }

  useLayoutEffect(() => {
    const el = box.current!
    if (props.value === shown.current) return
    const focused = document.activeElement === el
    el.replaceChildren(...draftParts(props.value).filter(Boolean).map((part) => {
      const ref = draftRef(part)
      return ref ? slotOf(ref.kind, ref.key) : document.createTextNode(part)
    }))
    shown.current = props.value
    refresh()
    if (focused) caretToEnd(el)
  }, [props.value]) // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    const keep = () => {
      const sel = document.getSelection()
      if (sel && sel.rangeCount && box.current?.contains(sel.getRangeAt(0).startContainer)) lastRange.current = sel.getRangeAt(0).cloneRange()
    }
    document.addEventListener('selectionchange', keep)
    return () => document.removeEventListener('selectionchange', keep)
  }, [])

  /** The caret's range in the box: the live one, else where it last was, else the end. */
  const caret = (): Range => {
    const el = box.current!
    const sel = document.getSelection()
    if (sel && sel.rangeCount && el.contains(sel.getRangeAt(0).startContainer)) return sel.getRangeAt(0)
    if (lastRange.current && el.contains(lastRange.current.startContainer)) return lastRange.current
    const r = document.createRange()
    r.selectNodeContents(el)
    r.collapse(false)
    return r
  }

  /** The box's text up to the start of [at], refs included. */
  const textBefore = (at: Range): string => {
    const r = document.createRange()
    r.setStart(box.current!, 0)
    r.setEnd(at.startContainer, at.startOffset)
    const tmp = document.createElement('div')
    tmp.appendChild(r.cloneContents())
    return serialize(tmp)
  }

  const reveal = () => {
    const el = box.current
    if (!el || el.scrollHeight <= el.clientHeight) return
    const r = caret().cloneRange()
    r.collapse(false)
    let at = r.getClientRects()[0]
    if (!at) {
      // A caret on an empty line has no box of its own; the letter after it has. At the text's end there is none.
      const node = r.startContainer
      if (node.nodeType === Node.TEXT_NODE && r.startOffset < (node.nodeValue ?? '').length) r.setEnd(node, r.startOffset + 1)
      at = r.getClientRects()[0]
    }
    if (!at) { el.scrollTop = el.scrollHeight; return }
    const seen = el.getBoundingClientRect()
    const edge = parseFloat(getComputedStyle(el).lineHeight) / 2
    if (at.bottom > seen.bottom - edge) el.scrollTop += at.bottom - seen.bottom + edge
    else if (at.top < seen.top + edge) el.scrollTop -= seen.top + edge - at.top
  }

  /** Takes [n] characters before the caret out when they sit in its text node (the typed `@name` or `/cmd`). */
  const cut = (r: Range, n: number) => {
    if (n > 0 && r.startContainer.nodeType === Node.TEXT_NODE && r.startOffset >= n) {
      r.setStart(r.startContainer, r.startOffset - n)
    }
    r.deleteContents()
  }

  const place = (r: Range, nodes: Node[]) => {
    const el = box.current!
    for (const n of [...nodes].reverse()) r.insertNode(n)
    const after = document.createRange()
    after.setStartAfter(nodes[nodes.length - 1])
    after.collapse(true)
    el.focus()
    const sel = document.getSelection()!
    sel.removeAllRanges()
    sel.addRange(after)
    lastRange.current = after.cloneRange()
    changed()
  }

  useImperativeHandle(handle, () => ({
    // Back to where the caret was, or the end of the text.
    focus: () => {
      const el = box.current
      if (!el || document.activeElement === el) return
      const r = caret()
      el.focus()
      const sel = document.getSelection()!
      sel.removeAllRanges()
      sel.addRange(r)
    },
    before: () => {
      const el = box.current
      const sel = document.getSelection()
      if (!el || !sel || !sel.rangeCount || !el.contains(sel.getRangeAt(0).startContainer)) return ''
      return textBefore(sel.getRangeAt(0))
    },
    insertRef: (kind, key, replace = 0) => {
      const r = caret()
      cut(r, replace)
      // Right after a word it gets a space, or the agent would read the word and the file's path as one.
      const lead = /\S$/.test(textBefore(r)) ? [document.createTextNode(' ')] : []
      place(r, [...lead, slotOf(kind, key), document.createTextNode(' ')])
    },
    insertText: (text, replace = 0) => {
      const r = caret()
      cut(r, replace)
      place(r, [document.createTextNode(text)])
    },
    reveal,
  }))

  return (
    <div className="ref-box" ref={frame}>
      <div
        ref={box}
        className={`ref-input${props.value ? '' : ' empty'}${props.className ? ` ${props.className}` : ''}`}
        contentEditable="plaintext-only"
        role="textbox"
        aria-multiline
        aria-label={props.label ?? 'Message'}
        data-placeholder={props.placeholder}
        suppressContentEditableWarning
        onInput={changed}
        onScroll={measure}
        onFocus={props.onFocus}
        onKeyDown={props.onKeyDown}
        onKeyUp={(e) => props.onCaret?.(e.key)}
        onClick={() => props.onCaret?.()}
        onPaste={(e) => {
          if (e.clipboardData.files.length) { e.preventDefault(); props.onFiles?.(e.clipboardData.files) }
        }}
        onDrop={(e) => {
          if (e.dataTransfer.files.length && props.onFiles) { e.preventDefault(); props.onFiles(e.dataTransfer.files) }
        }}
      />
      {slots.map((s, i) => {
        const [kind, key] = (s.dataset.ref ?? '').split(/:(.*)/s) as ['file' | 'chat', string]
        return createPortal(props.renderRef(kind, key), s, `${s.dataset.ref}-${i}`)
      })}
    </div>
  )
})

function caretToEnd(el: HTMLElement) {
  const r = document.createRange()
  r.selectNodeContents(el)
  r.collapse(false)
  const sel = document.getSelection()
  sel?.removeAllRanges()
  sel?.addRange(r)
}
