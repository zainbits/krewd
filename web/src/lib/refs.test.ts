import { test } from 'node:test'
import assert from 'node:assert/strict'
import { draftParts, draftWords, incoming, outgoing, plainRefs, segments } from './refs.ts'

const chatA = '8f9a1c2e-0000-4000-8000-000000000001'
const chatB = '8f9a1c2e-0000-4000-8000-000000000002'

test('a draft goes out with refs by position, only what it places, in placed order', () => {
  const uploads = [{ key: 'k-unused-1', id: 'u0', name: 'old.txt', size: 1 }, { key: 'k-shot-22', id: 'u1', name: 'shot.png', size: 2 }]
  const chats = [{ id: chatA, title: 'Phone' }, { id: chatB, title: 'Trip' }]
  const out = outgoing(`check [[chat:${chatB}]] and [[file:k-shot-22]] then [[chat:${chatA}]] [[file:k-gone-99]] `, uploads, chats)
  assert.equal(out.text, 'check [[chat:0]] and [[file:0]] then [[chat:1]]')
  assert.deepEqual(out.uploads.map((u) => u.id), ['u1'])
  assert.deepEqual(out.chats.map((c) => c.id), [chatB, chatA])
})

test('files placed in margin notes share the message\'s list with its text', () => {
  const uploads = [{ key: 'k-note-1', id: 'u0' }, { key: 'k-text-2', id: 'u1' }, { key: 'k-left-3', id: 'u2' }]
  const out = outgoing('see [[file:k-text-2]]', uploads, [], ['this [[file:k-note-1]] ', '', '[[file:k-text-2]] again [[file:k-gone-9]]'])
  assert.equal(out.text, 'see [[file:0]]')
  assert.deepEqual(out.notes, ['this [[file:1]]', '', '[[file:0]] again'])
  assert.deepEqual(out.uploads.map((u) => u.id), ['u1', 'u0'])
})

test('a sent text splits into text and refs, and reads with names', () => {
  assert.deepEqual(segments('see [[file:0]] in [[chat:1]]!'), [
    { text: 'see ' }, { kind: 'file', n: 0 }, { text: ' in ' }, { kind: 'chat', n: 1 }, { text: '!' },
  ])
  assert.equal(plainRefs('see [[file:0]] in [[chat:0]]', [{ name: 'shot.png' }], [{ id: chatA, title: 'Phone' }]), 'see shot.png in Phone')
  assert.equal(draftWords(`[[chat:${chatA}]]  `), '')
})

test('a draft splits into text and its refs only', () => {
  const id = '8f9a1c2e-0000-4000-8000-000000000001'
  assert.deepEqual(draftParts(`a [[chat:${id}]] b`), ['a ', `[[chat:${id}]]`, ' b'])
})

test('a sent message opens as a draft and goes out the same', () => {
  const files = [{ id: '/a.png' }, { id: '/b.png' }, { id: '/c.txt' }]
  const chats = [{ id: chatA, title: 'Phone' }, { id: chatB, title: 'Trip' }]
  const back = incoming('see [[file:1]] in [[chat:0]]', files, chats, ['this [[file:0]]', ''], (_f, i) => `key-${i}-x`)
  assert.equal(back.text, `see [[file:key-1-x]] in [[chat:${chatA}]] [[file:key-2-x]] [[chat:${chatB}]] `)
  assert.deepEqual(back.notes, ['this [[file:key-0-x]]', ''])
  const out = outgoing(back.text, files.map((f, i) => ({ ...f, key: back.keys[i] })), chats, back.notes)
  assert.equal(out.text, 'see [[file:0]] in [[chat:0]] [[file:1]] [[chat:1]]')
  assert.deepEqual(out.uploads.map((u) => u.id), ['/b.png', '/c.txt', '/a.png'])
  assert.deepEqual(out.notes, ['this [[file:2]]', ''])
})
