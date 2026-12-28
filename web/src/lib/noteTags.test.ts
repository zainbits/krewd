import assert from 'node:assert/strict'
import { test } from 'node:test'
import { NotedTurn, noteTags } from './noteTags.ts'
import { Timeline } from './timeline.ts'

const at = (text: string, count = 3) => noteTags(text, count).map((t) => `${text.slice(t.start, t.end)}=${t.notes.join('+')}`)

test('a reply names notes by their number', () => {
  assert.deepEqual(at('[1] and [3] Agreed.'), ['[1]=1', '[3]=3'])
  assert.deepEqual(at('Both [1, 2] and [1][3].'), ['[1, 2]=1+2', '[1]=1', '[3]=3'])
  assert.deepEqual(at('([2])'), ['[2]=2'])
})
test('other brackets stay as they are', () => {
  assert.deepEqual(at('list[1], f(x)[2], grid[0][1], [4], [0], [x], [ 1 ], [1, 9]'), [])
  assert.deepEqual(at('[1]', 0), [])
})
test('the notes are those of the message before the reply', () => {
  const t = new NotedTurn<string>()
  t.joined('a', 2); assert.equal(t.now, 'a')
  t.replied(); t.joined('b', 0); assert.equal(t.now, 'a') // steered in, without notes
  t.joined('c', 1); assert.equal(t.now, 'c')
  t.replied(); t.ended(); assert.equal(t.now, 'c') // what the agent adds by itself
  t.joined('d', 0); assert.equal(t.now, undefined)
  t.ended(); t.joined('e', 1); t.joined('f', 1); assert.equal(t.now, undefined) // ran together
  t.replied(); t.joined('g', 1); assert.equal(t.now, 'g')
})
test('a queued message counts from when the agent gets it', () => {
  const t = new Timeline()
  let seq = 0
  const e = (kind: string, payload: any) => t.apply({ seq: ++seq, session_id: 'c', kind, payload, created_at: '' } as any)
  const answers = (id: string) => { const x: any = t.items.find((i) => i.key === `text-${id}`); return x.noted?.notes.map((n: any) => n.note) }
  e('user', { text: 'go' }); e('text', { message_id: 'r1', text: 'Working' })
  e('user', { text: '', message_id: 'm1', notes: [{ quote: 'q', note: 'n' }] })
  e('text', { message_id: 'r2', text: 'still' })
  assert.equal(answers('r2'), undefined)
  e('turn_end', {}); e('message', { id: 'm1', state: 'delivered' }); e('text', { message_id: 'r3', text: '[1] yes' })
  assert.deepEqual(answers('r3'), ['n'])
})
