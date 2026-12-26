import { test } from 'node:test'
import assert from 'node:assert/strict'
import { isMod, shortcutKeys, tabKey } from './shortcuts.ts'

const press = (key: string, ...held: ('ctrl' | 'meta' | 'alt' | 'shift')[]) =>
  ({ key, ctrlKey: held.includes('ctrl'), metaKey: held.includes('meta'), altKey: held.includes('alt'), shiftKey: held.includes('shift') })

test('the shortcut key is ⌘ on a Mac and Ctrl elsewhere, never the other one', () => {
  assert.equal(isMod(press('k', 'meta'), true), true)
  assert.equal(isMod(press('k', 'ctrl'), true), false) // the Mac's own: delete to the end of the line
  assert.equal(isMod(press('k', 'ctrl'), false), true)
  assert.equal(isMod(press('k', 'meta'), false), false)
  assert.equal(isMod(press('O', 'ctrl', 'shift'), false), true)
  assert.equal(isMod(press('k', 'ctrl', 'alt'), false), false) // AltGr
})

test('the names shown', () => {
  assert.deepEqual(shortcutKeys(true), { find: ['⌘', 'K'], newTask: ['⇧', '⌘', 'O'], send: ['Return'], newLine: ['⇧', 'Return'] })
  assert.deepEqual(shortcutKeys(false), { find: ['Ctrl', 'K'], newTask: ['Ctrl', 'Shift', 'O'], send: ['Enter'], newLine: ['Shift', 'Enter'] })
})

test("a tab's keys from a Mac: ⌘ is Ctrl, ⌘ and an arrow the line's or the page's end, ⌥ and an arrow a word", () => {
  const key = (k: string, ...modifiers: string[]) => ({ type: 'key', key: k, modifiers })
  assert.deepEqual(tabKey(press('c', 'meta'), true), key('c', 'ctrl'))
  assert.deepEqual(tabKey(press('Z', 'meta', 'shift'), true), key('z', 'ctrl', 'shift'))
  assert.deepEqual(tabKey(press('ArrowLeft', 'meta'), true), key('Home'))
  assert.deepEqual(tabKey(press('ArrowRight', 'meta', 'shift'), true), key('End', 'shift'))
  assert.deepEqual(tabKey(press('ArrowUp', 'meta'), true), key('Home', 'ctrl'))
  assert.deepEqual(tabKey(press('ArrowDown', 'meta'), true), key('End', 'ctrl'))
  assert.deepEqual(tabKey(press('ArrowLeft', 'alt'), true), key('ArrowLeft', 'ctrl'))
  assert.deepEqual(tabKey(press('ß', 'alt'), true), { type: 'text', text: 'ß' })
})

test("a tab's keys from Windows or Linux are as pressed", () => {
  assert.deepEqual(tabKey(press('ArrowLeft', 'ctrl'), false), { type: 'key', key: 'ArrowLeft', modifiers: ['ctrl'] })
  assert.deepEqual(tabKey(press('ArrowLeft', 'alt'), false), { type: 'key', key: 'ArrowLeft', modifiers: ['alt'] })
  assert.deepEqual(tabKey(press(' '), false), { type: 'key', key: 'Space', modifiers: [] })
  assert.equal(tabKey(press('x', 'alt'), false), null)
})
