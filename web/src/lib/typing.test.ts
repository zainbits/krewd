import { test } from 'node:test'
import assert from 'node:assert/strict'
import { typed } from './typing.ts'

test('letters, Backspace, a replaced word and an emoji', () => {
  assert.deepEqual(typed('--', '--a'), { removed: 0, added: 'a' })
  assert.deepEqual(typed('--ab', '--a'), { removed: 1, added: '' })
  assert.deepEqual(typed('--teh', '--the '), { removed: 2, added: 'he ' })
  assert.deepEqual(typed('--hi👍', '--hi'), { removed: 1, added: '' })
  assert.deepEqual(typed('--hi', '--hi\n'), { removed: 0, added: '\n' })
})
