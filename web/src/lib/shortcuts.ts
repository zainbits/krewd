/**
 * Keyboard shortcuts as this computer has them: ⌘ on a Mac (an iPad or iPhone with a keyboard too), Ctrl elsewhere,
 * and the key names the page shows for them. On a Mac Ctrl stays the system's own (Ctrl+K deletes to the line's end).
 */
export const APPLE = /Mac|iPhone|iPad|iPod/.test(globalThis.navigator?.platform ?? '')

type Press = Pick<KeyboardEvent, 'key' | 'ctrlKey' | 'metaKey' | 'altKey' | 'shiftKey'>

/** Whether that is the shortcut modifier alone (Shift aside): AltGr, for one, comes as Ctrl and Alt. */
export const isMod = (e: Press, apple = APPLE) => !e.altKey && (apple ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey)

/** The keys of each shortcut, in the order this system writes them. */
export const shortcutKeys = (apple = APPLE) => {
  const enter = apple ? 'Return' : 'Enter'
  return {
    find: apple ? ['⌘', 'K'] : ['Ctrl', 'K'],
    newTask: apple ? ['⇧', '⌘', 'O'] : ['Ctrl', 'Shift', 'O'],
    send: [enter],
    newLine: [apple ? '⇧' : 'Shift', enter],
  }
}
export const KEYS = shortcutKeys()
export const ENTER = KEYS.send[0]

const NAMED = new Set(['Enter', 'Backspace', 'Delete', 'Tab', 'Escape', 'ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End', 'PageUp', 'PageDown'])
/** A Mac's ⌘ with an arrow goes to the end of the line or the page: Home and End on the server's Linux, with Ctrl for the page. */
const TO_END: Record<string, [key: string, page: boolean]> = {
  ArrowLeft: ['Home', false], ArrowRight: ['End', false], ArrowUp: ['Home', true], ArrowDown: ['End', true],
}

/** A key pressed in a tab's live view as the server's input: typed text, or a named key / shortcut with modifiers (a Mac's ⌘ is Ctrl there). */
export function tabKey(e: Press, apple = APPLE): Record<string, unknown> | null {
  const shift = e.shiftKey ? ['shift'] : []
  const end = apple && e.metaKey ? TO_END[e.key] : undefined
  if (end) return { type: 'key', key: end[0], modifiers: [...(end[1] ? ['ctrl'] : []), ...shift] }
  const ctrl = e.ctrlKey || (apple && e.metaKey)
  // On a Mac, ⌥ with an arrow or Backspace moves or deletes a word, which is Ctrl on the server's Linux.
  const wordAlt = apple && e.altKey && /^(Arrow|Backspace|Delete)/.test(e.key)
  const modifiers = [...(ctrl || wordAlt ? ['ctrl'] : []), ...(e.altKey && !apple ? ['alt'] : []), ...shift]
  if (NAMED.has(e.key)) return { type: 'key', key: e.key, modifiers }
  if (e.key.length === 1) {
    if (ctrl && /^[a-z0-9]$/i.test(e.key)) return { type: 'key', key: e.key.toLowerCase(), modifiers }
    if (ctrl || (!apple && e.altKey)) return null
    return e.key === ' ' ? { type: 'key', key: 'Space', modifiers: [] } : { type: 'text', text: e.key }
  }
  return null
}
