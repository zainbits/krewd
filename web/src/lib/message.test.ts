/** The line under each message. The same cases as the app's MessageFootTest.kt. */
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { messageTime, sentText } from './message.ts'
import { Timeline, type TextItem } from './timeline.ts'

const now = new Date(2026, 11, 27, 14, 40, 0)
const at = (...p: [number, number, number, number, number, number?]) => messageTime(new Date(...p).toISOString(), now)

test('a time reads as people say it', () => {
  assert.equal(at(2026, 11, 27, 14, 39, 30), 'just now')
  assert.equal(at(2026, 11, 27, 14, 40, 20), 'just now') // the server's clock is a little ahead
  assert.equal(at(2026, 11, 27, 14, 39, 0), '14:39')
  assert.equal(at(2026, 11, 27, 0, 5), '00:05')
  assert.equal(at(2026, 11, 26, 9, 10), 'Yesterday 09:10')
  assert.equal(at(2026, 11, 25, 23, 59), '25 Dec, 23:59')
  assert.equal(at(2026, 8, 3, 18, 5), '3 Sep, 18:05')
  assert.equal(at(2025, 11, 24, 18, 5), '24 Dec 2025, 18:05')
  assert.equal(messageTime(new Date(2026, 11, 31, 23, 50).toISOString(), new Date(2027, 0, 1, 0, 10)), 'Yesterday 23:50')
  assert.equal(messageTime(undefined, now), '')
  assert.equal(messageTime('soon', now), '')
})

test('a sent message copies as text, with names for its files and chats', () => {
  const m = { text: 'See [[file:0]] and [[chat:0]] ', notes: [], attachments: [{ name: 'plan.pdf' }], chats: [{ id: 'c1', title: 'Garden plans' }] as any }
  assert.equal(sentText(m), 'See plan.pdf and Garden plans')
  assert.equal(sentText({ ...m, text: '' }), '')
  const notes = [{ quote: 'Bench one\nBench two', note: 'like [[file:0]]' }, { quote: 'Two weeks' }]
  assert.equal(sentText({ ...m, text: 'Go on', notes }), '> Bench one\n> Bench two\nlike plan.pdf\n\n> Two weeks\n\nGo on')
})

test('a message has the time it was sent, a reply the time it was finished', () => {
  const t = new Timeline()
  const ev = (seq: number, kind: string, payload: any, created_at?: string) => t.apply({ seq, session_id: 's', kind, payload, created_at } as any)
  ev(1, 'user', { text: 'Hi', message_id: 'm1', delivery: 'queue', waits: true }, '2026-12-27T10:00:00+00:00')
  ev(2, 'message', { id: 'm1', state: 'delivered' }, '2026-12-27T10:05:00+00:00')
  ev(3, 'text', { message_id: 'r1', role: 'assistant', text: 'Hel' }, '2026-12-27T10:05:10+00:00')
  ev(4, 'text', { message_id: 'r1', role: 'assistant', text: 'lo' }, '2026-12-27T10:05:20+00:00')
  const [user, reply] = t.snapshot() as [{ at?: string }, TextItem]
  assert.equal(user.at, '2026-12-27T10:00:00+00:00')
  assert.deepEqual([reply.text, reply.at], ['Hello', '2026-12-27T10:05:20+00:00'])
})
