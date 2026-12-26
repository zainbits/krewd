import { test } from 'node:test'
import assert from 'node:assert/strict'
import type { Session } from './models'
import { linkedChats, linkedSummary } from './linked.ts'
import { ago, chatStarted, miniWords, contextLine, tokensShort } from './format.ts'

const chat = (id: string, status = 'idle', more: Partial<Session> = {}) =>
  ({ id, engine: 'claude', title: `Chat ${id}`, status, created_at: '', updated_at: '2026-12-26T08:00:00Z', ...more }) as Session
const sub = { parent_id: 'me', returns: true }
const say = (me: Session, all: Session[]) => { const s = linkedSummary(linkedChats(me, all)); return s && [s.title, s.status, s.single?.session.id ?? null] }

test('quiet ones show no pill', () => {
  const linked = linkedChats(chat('me'), [chat('me'), chat('a', 'idle', sub), chat('other')])
  assert.deepEqual(linked.map((l) => l.session.id), ['a'])
  assert.equal(linkedSummary(linked), null)
  assert.equal(linkedSummary([]), null)
})
test('one is named and several are counted', () => {
  assert.deepEqual(say(chat('me'), [chat('a', 'running', sub), chat('b', 'idle', sub)]), ['Chat a', 'working', 'a'])
  assert.deepEqual(say(chat('me'), [chat('b', 'idle', { ...sub, unread: true }), chat('a', 'running', sub)]), ['2 sub-agents', '1 working', null])
  assert.deepEqual(say(chat('me'), [chat('a', 'waiting', { parent_id: 'me' }), chat('b', 'running', sub)]), ['2 linked chats', '1 needs you', null])
})
test('a prompted chat counts while it owes a reply, and the parent never', () =>
  assert.deepEqual(say(chat('me', 'idle', { parent_id: 'p', waiting_on: ['x', 'p'] }), [chat('p', 'running'), chat('x')]), ['Chat x', 'waiting', 'x']))
test('archived children are left out', () =>
  assert.deepEqual(linkedChats(chat('me'), [chat('a', 'running', { parent_id: 'me', archived: true })]), []))

test('the minimised message says how long it is and how it ends', () => {
  assert.deepEqual(miniWords('', ['2 files']), ['Your message · 2 files', ''])
  assert.deepEqual(miniWords(' one ', []), ['Your message · 1 word', 'one'])
  assert.deepEqual(miniWords('a b c d e f g\nh i j', ['1 note']), ['Your message · 10 words · 1 note', '… b c d e f g h i j'])
})
test('when a chat was active and started', () => {
  const now = Date.parse('2026-12-26T12:00:00Z')
  assert.deepEqual(['2026-12-26T11:59:40Z', '2026-12-26T11:56:00Z', '2026-12-26T09:00:00Z', '2026-12-25T10:00:00Z', '2026-12-20T10:00:00Z', 'x'].map((t) => ago(t, now)),
    ['just now', '4 min ago', '3 h ago', '1 day ago', '6 days ago', 'earlier'])
  const noon = new Date(2026, 11, 26, 12)
  assert.equal(chatStarted(new Date(2026, 11, 26, 9, 5).toISOString(), noon), 'Started today at 9:05')
  assert.equal(chatStarted(new Date(2026, 11, 25, 21, 0).toISOString(), noon), 'Started yesterday at 21:00')
  assert.equal(chatStarted(undefined, noon), null)
})

test('the context card says what is used, the window and what is left', () => {
  assert.equal(contextLine(100000, 400000), '100,000 of 400,000 tokens · 300,000 left')
  assert.equal(contextLine(310000, 300000), '310,000 of 300,000 tokens · 0 left')
  assert.deepEqual([400000, 1000000, 350000].map(tokensShort), ['400k', '1M', '350k'])
})
