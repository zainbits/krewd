import assert from 'node:assert/strict'
import { test } from 'node:test'
import { folds, pipOf, sideOf } from './pip.ts'

// A view 180 wide in a chat 400 wide (the same cases as the app's PipTest.kt).
test('the side is the half its middle is in', () => {
  assert.equal(sideOf(208, 180, 400), 'right')
  assert.equal(sideOf(12, 180, 400), 'left')
  assert.equal(sideOf(109, 180, 400), 'left')
  assert.equal(sideOf(111, 180, 400), 'right')
})

test('it folds with more than 40 of it past an edge', () => {
  assert.equal(folds(260, 180, 400, 300, 52), false)
  assert.equal(folds(261, 180, 400, 300, 53), true)
  assert.equal(folds(-40, 180, 400, 100, -52), false)
  assert.equal(folds(-41, 180, 400, 100, -53), true)
})

test('it folds with the pointer at the edge, when it went there', () => {
  assert.equal(folds(230, 180, 400, 381, 22), true)
  assert.equal(folds(230, 180, 400, 380, 22), false)
  assert.equal(folds(230, 180, 400, 460, 22), true) // a mouse goes past the chat
  assert.equal(folds(-8, 180, 400, 19, -20), true)
  // Picked up near the edge and moved up or a little: still a drag to a corner.
  assert.equal(folds(208, 180, 400, 385, 0), false)
  assert.equal(folds(12, 180, 400, 15, -10), false)
})

test('a fold lasts for its turn, and goes with its tab', () => {
  const fold = { key: 'k1', side: 'right' as const, y: 120 }
  const view = { tab: 'T1', key: 'k1' }
  assert.deepEqual(pipOf(view, undefined, []), { tab: 'T1', folded: null })
  assert.deepEqual(pipOf(view, fold, []), { tab: 'T1', folded: fold })
  assert.deepEqual(pipOf({ tab: 'T2', key: 'k1' }, fold, []), { tab: 'T2', folded: fold })
  assert.deepEqual(pipOf({ tab: 'T1', key: 'k2' }, fold, []), { tab: 'T1', folded: null })
  assert.equal(pipOf(null, fold, []), undefined)
  assert.equal(pipOf(view, fold, ['T1']), undefined)
})
