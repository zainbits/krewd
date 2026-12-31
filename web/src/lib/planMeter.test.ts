import test from 'node:test'
import assert from 'node:assert/strict'
import { lowWindow, resetTime, windowName } from './planMeter.ts'

test('the weekly warning leaves the centre on the short window', () => {
  const now = Date.parse('2026-12-29T04:12:00Z')
  const five = { minutes: 300, used_percent: 46, resets_at: '2026-12-29T05:00:00Z' }
  const week = { minutes: 10080, used_percent: 92, resets_at: null }
  const windows = [five, week]
  assert.equal(lowWindow(windows, now), week)
  assert.equal(windows[0], five)
  assert.equal(resetTime(five, now)?.left, 'in 48m')
  assert.equal(resetTime(week, now), null)
  assert.equal(windowName(week.minutes), 'Weekly')
  assert.equal(lowWindow([{ ...five, used_percent: 100 }], now + 3600000), undefined)
})

test('countdown retains minutes for weekly limits and stops at the exact reset', () => {
  const w = { minutes: 10080, used_percent: 15, resets_at: '2026-12-31T10:00:00Z' }
  const at = Date.parse(w.resets_at)
  assert.equal(resetTime(w, at - 93780000)?.left, 'in 1d 2h 3m')
  assert.equal(resetTime(w, at - 7380000)?.left, 'in 2h 3m')
  assert.equal(resetTime(w, at - 500)?.left, 'in 1m')
  assert.equal(resetTime(w, at)?.left, 'Reset due')
})
