import assert from 'node:assert/strict'
import { test } from 'node:test'
import type { Wait } from './models.ts'
import { waitNote, waitTime, waitTitle } from './waits.ts'

// The same cases as the app's WaitsTest.kt.
const at = (h: number, m: number) => { const d = new Date(); d.setHours(h, m, 0, 0); return d.toISOString() }
const wait: Wait = { id: '1', session_id: 'c', what: 'the full render', status: 'waiting', created_at: at(9, 5), own: false }

test('says when it is expected, or since when it waits', () => {
  assert.equal(waitTime(wait), 'Since 09:05')
  assert.equal(waitTime({ ...wait, expect_at: at(10, 15) }, Date.parse(at(9, 30))), 'Expected 10:15, in 45 min')
  assert.equal(waitTime({ ...wait, expect_at: at(10, 15) }, Date.parse(at(10, 27))), 'Expected 10:15, 12 min late')
  assert.equal(waitTime({ ...wait, at: at(10, 15) }, Date.parse(at(9, 30))), 'At 10:15, in 45 min')
  assert.equal(waitTime({ ...wait, expect_at: at(10, 15), status: 'failed' }), 'Since 09:05')
})

test('warns only where the owner has to know', () => {
  assert.equal(waitNote(wait), null)
  assert.match(waitNote({ ...wait, status: 'failed' }) ?? '', /Wake it again/)
  assert.match(waitNote({ ...wait, own: true }) ?? '', /lost if Krewd restarts/)
  assert.equal(waitTitle(wait), 'The full render')
  assert.notEqual(waitTitle({ ...wait, own: true, what: '' }), '')
})

test('a retry reports progress and the reason it stopped', () => {
  assert.equal(waitNote({ ...wait, status: 'failed', detail: 'Usage limit' }), 'Usage limit')
  assert.equal(waitNote({ ...wait, status: 'woken', waking: true }), 'Waking…')
})
