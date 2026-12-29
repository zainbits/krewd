import test from 'node:test'
import assert from 'node:assert/strict'
import { blockerAction, blockerLabel, isReady, cardLine, cardTime, cardsByStage, heavyBefore, madeIn, madeLine, minutesWords, outsideWords, placeOf, planWords, positionIn, sizeWords, stagesFor, usedWords, weightOf, type Board, type BoardCard, type Stage } from './board.ts'

const now = Date.parse('2026-12-27T10:00:00Z')
const GB = 2 ** 30
const card = (id: string, stage: Stage, more: Partial<BoardCard> = {}): BoardCard => ({ id, title: id, idea: '', stage, position: 1, stage_at: '', updated_at: '', ...more })
const planned = { planned_at: '2026-12-27T09:00:00+00:00', prompt_state: 'own' }

test('weights name what is heavy', () => {
  assert.equal(weightOf(card('a', 'assigned')), null)
  assert.equal(weightOf(card('a', 'assigned', { heavy: false })), 'Light')
  assert.equal(weightOf(card('a', 'assigned', { heavy: true, need_ram: 4 * GB, need_vram: 2 * GB })), 'Heavy · GPU + RAM')
  assert.equal(weightOf(card('a', 'assigned', { heavy: true, need_ram: 4 * GB, need_vram: 0 })), 'Heavy · RAM')
  assert.equal(weightOf(card('a', 'assigned', { heavy: true })), 'Heavy')
})

test('times read as on the board', () => {
  const times = { a: '2026-12-27T10:40:00+00:00', b: '2026-12-27T12:00:00+00:00' }
  assert.equal(cardTime(card('a', 'progress', { state: 'running' }), times, now), '~40 min')
  assert.equal(cardTime(card('a', 'progress', { state: 'needs' }), times, now), null)
  assert.equal(cardTime(card('b', 'assigned', planned), times, now), 'in ~2 h')
  assert.equal(cardTime(card('c', 'assigned'), times, now), 'new')
  assert.equal(cardTime(card('c', 'assigned', planned), times, now), '')
  assert.equal(cardTime(card('a', 'assigned', planned), { a: '2026-12-27T10:00:10+00:00' }, now), 'next')
  assert.equal(cardTime(card('d', 'review'), times, now), null)
})

test('lines say what a card waits for', () => {
  const blocked = { id: 'x', title: 'Trailer' }
  assert.equal(cardLine(card('a', 'assigned', { ...planned, line: 'After the reel' }), blocked), 'Waits for “Trailer”, which needs you')
  assert.equal(cardLine(card('a', 'assigned', { ...planned, line: 'After the reel' }), null), 'After the reel')
  assert.equal(cardLine(card('a', 'assigned', { prompt_state: 'check' }), blocked), 'Check the prompt, then it can start')
  assert.equal(cardLine(card('a', 'assigned'), null), 'Added after the last sweep')
  assert.equal(cardLine(card('a', 'assigned', { asks: true, thread: [{ by: 'manager', text: 'One sound?', at: '' }] }), null), 'One sound?')
  assert.equal(cardLine(card('a', 'backlog', { idea: 'maybe with\n\ncombos [[file:0]]', files: [{ name: 'photo.jpg', path: '' }] }), null), 'maybe with combos photo.jpg')
  assert.equal(cardLine(card('same', 'backlog', { idea: 'same' }), null), '')
})

test('a made card says where it stands', () => {
  const times = { a: '2026-12-27T10:20:00+00:00', n: '2026-12-27T10:00:10+00:00' }
  const line = (id: string, stage: Stage, more: Partial<BoardCard> = {}) => { const l = madeLine(card(id, stage, more), times, now); return l.tone ? `${l.text} [${l.tone}]` : l.text }
  assert.equal(line('a', 'backlog', { project: 'Krewd' }), 'Backlog · Krewd')
  assert.equal(line('a', 'backlog'), 'Backlog')
  assert.equal(line('a', 'assigned'), 'Assigned · the next sweep plans it')
  assert.equal(line('a', 'assigned', planned), 'Assigned · starts in ~20 min')
  assert.equal(line('n', 'assigned', planned), 'Assigned · next in line')
  assert.equal(line('x', 'assigned', planned), 'Assigned')
  assert.equal(line('a', 'assigned', { prompt_state: 'check' }), 'Prompt to check [needs]')
  assert.equal(line('a', 'assigned', { asks: true }), 'Question for you [needs]')
  assert.equal(line('a', 'progress', { state: 'running', progress: 60 }), 'In progress · 60% [works]')
  assert.equal(line('a', 'progress', { state: 'running' }), 'In progress [works]')
  assert.equal(line('a', 'progress', { state: 'needs', line: 'Which corner first?' }), 'Needs you: Which corner first? [needs]')
  assert.equal(line('a', 'paused'), 'Paused')
  assert.equal(line('a', 'review'), 'Ready for review [works]')
  assert.equal(line('a', 'done'), 'Done [done]')
})

test('a chat finds the cards it made, first made first', () => {
  const from = { id: 'chat', title: 'Mock' }
  const cards = [card('b', 'backlog', { from_chat: from, created_at: '2026-12-27T10:00:01Z' }), card('a', 'done', { from_chat: from, created_at: '2026-12-27T10:00:00Z' }), card('c', 'backlog'), card('d', 'backlog', { from_chat: { id: 'other', title: '' } })]
  assert.deepEqual(madeIn(cards, 'chat').map((c) => c.id), ['a', 'b'])
  assert.deepEqual(madeIn(cards, null), [])
})

test('cards stand in their order, and a moved one lands where it was dropped', () => {
  const [a, b, c] = [card('a', 'assigned', { position: 3, ...planned }), card('b', 'assigned', { position: 1 }), card('c', 'assigned', { position: 2, ...planned })]
  const there = cardsByStage([a, b, c]).assigned
  assert.deepEqual(there.map((x) => x.id), ['b', 'c', 'a'])
  assert.deepEqual(there.map((x) => placeOf(x, there)), ['?', '1', '2'])
  assert.equal(positionIn(there, 'assigned', true, 'b'), 0)
  assert.equal(positionIn(there, 'assigned', true, 'a'), 2.5)
  assert.equal(positionIn(there, 'assigned', true, null), 4)
  assert.equal(positionIn(there, 'backlog', false, null), 0)
  assert.equal(positionIn([], 'assigned', true, null), 1)
})

test('sizes and minutes read like the server’s', () => {
  assert.equal(sizeWords(4 * GB), '4 GB')
  assert.equal(sizeWords(644245094), '0.6 GB')
  assert.equal(usedWords(14 * GB, 16 * GB), '14 of 16 GB')
  assert.equal(minutesWords(89), '89 min')
  assert.equal(minutesWords(90), '1.5 h')
  assert.equal(minutesWords(120), '2 h')
  assert.equal(planWords(card('a', 'assigned', { minutes: 25, need_ram: 3 * GB, need_vram: 2 * GB })), 'About 25 min, 3 GB of RAM and 2 GB on the GPU')
  assert.equal(planWords(card('a', 'assigned')), 'Almost no memory')
  assert.equal(outsideWords({ ram_total: 1, ram_used: 1, gpu_total: 0, gpu_used: 0, outside: { chats: 2, ram: 3 * GB, vram: GB } }), '2 chats outside the board use 3 GB and 1 GB on the GPU')
})

test('paused and review need a chat', () => {
  assert.deepEqual(stagesFor(card('a', 'backlog')), ['assigned', 'progress', 'done'])
  assert.ok(stagesFor(card('a', 'progress', { session_id: 's' })).includes('paused'))
})

test('changes wait only for another heavy card, and only when this one is not light', () => {
  const board = { heavy: { id: 'h', title: 'Render' } } as Board
  assert.equal(heavyBefore(board, card('a', 'review', { heavy: true }))?.title, 'Render')
  assert.equal(heavyBefore(board, card('a', 'review'))?.title, 'Render')
  assert.equal(heavyBefore(board, card('a', 'review', { heavy: false })), null)
  assert.equal(heavyBefore(board, card('a', 'progress', { heavy: true })), null)
  assert.equal(heavyBefore(board, card('h', 'review', { heavy: true })), null)
  assert.equal(heavyBefore(board, undefined), null)
})

test('distinguishes real questions, failed work and reviews, and respects server readiness', () => {
  const c = card('c', 'progress', { state: 'needs', blocker: { kind: 'question', text: 'Which folder?' } })
  assert.equal(cardLine(c), 'Which folder?')
  assert.equal(blockerAction(c), 'Answer')
  assert.equal(blockerAction({ ...c, blocker: null }), 'Open chat')
  const failed = { ...c, blocker: { kind: 'failure', text: 'Usage limit' } }
  assert.equal(blockerLabel(failed), 'Stopped')
  assert.equal(blockerAction(failed), 'Recovery')
  assert.equal(isReady(card('q', 'assigned', { ...planned, ready: false })), false)
})
