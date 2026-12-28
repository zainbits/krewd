import assert from 'node:assert/strict'
import { test } from 'node:test'
import { isBack, pillWords, type ConnFacts } from './connPill.ts'

const T = 1_000_000
const words = (f: Partial<ConnFacts>, after: number) => pillWords({ kind: 'reconnecting', restartingSince: 0, downSince: 0, ...f }, T + after)

test('a restart the server announced counts up, on any connection', () => {
  assert.deepEqual(words({ kind: 'online', restartingSince: T }, 0), { tone: 'wait', text: 'Restarting Krewd… 0 s', why: false })
  assert.equal(words({ restartingSince: T, downSince: T + 300 }, 8_900)?.text, 'Restarting Krewd… 8 s')
  assert.equal(words({ kind: 'offline', restartingSince: T, downSince: T }, 40_000)?.text, 'Still restarting… 40 s')
  assert.equal(words({ kind: 'offline', restartingSince: T, downSince: T }, 90_000)?.text, 'Can’t reach Krewd')
})
test('without a word from the server it is a lost connection', () => {
  assert.equal(words({ kind: 'online' }, 60_000), null)
  assert.equal(words({ downSince: T }, 1_900), null)
  assert.equal(words({ downSince: T }, 2_000)?.text, 'Reconnecting…')
  assert.deepEqual(words({ kind: 'offline', downSince: T }, 16_000), { tone: 'lost', text: 'Can’t reach Krewd', why: true })
  assert.equal(words({ kind: 'nonetwork', downSince: T }, 5_000)?.text, 'No network')
  assert.equal(words({ kind: 'connecting', downSince: T }, 5_000), null)
})
test('back: after an announced restart, or as another version', () => {
  assert.equal(isBack(T, '0.73.0', '0.73.0'), true)
  assert.equal(isBack(0, '0.72.0', '0.73.0'), true)
  assert.equal(isBack(0, '0.73.0', '0.73.0'), false)
  assert.equal(isBack(0, '', '0.73.0'), false)
})
