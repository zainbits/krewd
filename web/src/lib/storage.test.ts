import assert from 'node:assert/strict'
import test from 'node:test'
import { Timeline } from './timeline.ts'

test('storage changes fold by turn, including a late acknowledgement', () => {
  const timeline = new Timeline()
  const apply = (seq: number, kind: string, id = '', state = '') =>
    timeline.apply({ seq, kind, session_id: 'chat', created_at: '', payload: { id, state, path: 'Download/example', op: 'put', label: '' } })
  apply(1, 'storage_request')
  assert.equal(timeline.snapshot().length, 0)
  apply(2, 'storage_activity', 'a', 'running')
  apply(3, 'storage_activity', 'a', 'done')
  apply(4, 'storage_activity', 'b', 'running')
  apply(5, 'turn_end')
  apply(6, 'storage_activity', 'c', 'done')
  apply(7, 'storage_activity', 'b', 'done')
  const rows = timeline.snapshot().filter((s) => s.type === 'storage')
  assert.deepEqual(rows.map((r) => r.steps.map((s) => [s.id, s.state])), [[['a', 'done'], ['b', 'done']], [['c', 'done']]])
})
