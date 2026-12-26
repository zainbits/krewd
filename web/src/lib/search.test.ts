import { test } from 'node:test'
import assert from 'node:assert/strict'
import type { Session } from './models'
import { findChats } from './search.ts'

const chat = (id: string, title: string, last_text: string, day: number) =>
  ({ id, title, last_text, updated_at: `2026-12-${day}T08:00:00Z` }) as Session
const chats = [
  chat('a', 'Flat hunt', 'The **landlord** replied, see [the letter](https://example.com/secret)', 20),
  chat('b', 'Landlord letter', 'Sent', 10),
  chat('c', 'Trip to Goa', 'Booked', 22),
  chat('d', 'landlord call', 'Notes saved', 15),
]
const ids = (q: string) => findChats(q, chats).map((s) => s.id).join('')

test('title matches come first, newest first, then the latest message', () => assert.equal(ids('landlord'), 'dba'))
test('every word must match, in any order and any case, across title and message', () => {
  assert.equal(ids('LETTER flat'), 'a')
  assert.equal(ids('landlord goa'), '')
})
test('a hidden link address does not match', () => assert.equal(ids('example.com'), ''))
test('nothing typed: every chat, newest first', () => assert.equal(ids('  '), 'cadb'))
