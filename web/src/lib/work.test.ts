import { test } from 'node:test'
import assert from 'node:assert/strict'
import { groupWork, Timeline, type ChatItem, type ToolItem } from './timeline.ts'
import { durationText, elapsedText, errorLine, quickKind, stepLine, toolView, workSummary } from './tools.ts'
import { pieces, wordMarks } from './diffWords.ts'
import type { DiffRow } from './diff.ts'

const tool = (id: string, extra: Partial<ToolItem> = {}): ToolItem =>
  ({ type: 'tool', key: `tool-${id}`, title: id, images: [], diffs: [], status: 'completed', ...extra })
const text = (key: string, role = 'assistant'): ChatItem => ({ type: 'text', key, role, text: key })
const diff = (path: string, adds = 1, dels = 0) => ({ path, patch: '@@ -1 +1 @@\n-a\n+b', adds, dels })

test('runs of tool calls and the thoughts among them become one work row; edits with a diff stand alone', () => {
  const items: ChatItem[] = [
    text('t0', 'thought'), text('r0'),
    tool('a'), text('th', 'thought'), tool('b'),
    tool('e', { kind: 'edit', diffs: [diff('x.ts')] }),
    tool('c'), text('r1'),
  ]
  const out = groupWork(items)
  assert.deepEqual(out.map((i) => i.type === 'work' ? `work:${i.steps.map((s) => s.key).join(',')}` : i.key),
    ['t0', 'r0', 'work:tool-a,th,tool-b', 'tool-e', 'work:tool-c', 'r1'])
  assert.equal(out[2].key, 'work-tool-a')
  const plain = [text('r')]
  assert.equal(groupWork(plain), plain)
})

test('a turn with more than one edit ends with the files it changed, each with all its edits', () => {
  const t = new Timeline()
  let seq = 0
  const ev = (kind: string, payload: any) => t.apply({ seq: ++seq, kind, payload } as any)
  ev('tool', { tool_call_id: '1', kind: 'edit', status: 'completed', diffs: [{ ...diff('src/a.ts', 2, 1), op: 'add' }] })
  ev('tool', { tool_call_id: '2', kind: 'edit', status: 'completed', diffs: [diff('src/b.ts', 3, 0)] })
  ev('tool', { tool_call_id: '3', kind: 'edit', status: 'completed', diffs: [diff('src/a.ts', 1, 4)] })
  ev('tool', { tool_call_id: '4', kind: 'edit', status: 'failed', diffs: [diff('src/c.ts')] })
  ev('turn_end', {})
  const last = t.items[t.items.length - 1]
  assert.equal(last.type, 'changes')
  if (last.type !== 'changes') return
  assert.deepEqual(last.files.map((f) => [f.path, f.adds, f.dels, f.op, f.diffs.length]), [['src/a.ts', 3, 5, 'add', 2], ['src/b.ts', 3, 0, undefined, 1]])
  // One edit: its own diff is enough.
  ev('tool', { tool_call_id: '5', kind: 'edit', status: 'completed', diffs: [diff('d.ts')] })
  ev('turn_end', {})
  assert.notEqual(t.items[t.items.length - 1].type, 'changes')
})

test('steps read as on the phone', () => {
  const cmd = tool('x', { kind: 'execute', input: JSON.stringify({ command: 'npm test\n--x', description: 'Run the tests' }) })
  assert.deepEqual(stepLine(cmd, toolView(cmd)), { line: 'Run the tests', mono: false })
  const bare = tool('y', { kind: 'execute', input: JSON.stringify({ command: 'ls -la\nmore' }) })
  assert.deepEqual(stepLine(bare, toolView(bare)), { line: 'ls -la', mono: true })
  const read = tool('r', { kind: 'read', title: 'Read a.ts' })
  const tap = tool('p', { kind: 'execute', input: JSON.stringify({ command: 'krewd phone tap 5' }), output: '' })
  const shot = tool('s', { kind: 'execute', input: JSON.stringify({ command: 'krewd phone tap 3; krewd phone shot' }) })
  const screen = tool('q', { kind: 'execute', input: JSON.stringify({ command: 'krewd phone screen --changes' }), output: 'Screen: WhatsApp (com.whatsapp) · 18 elements · x\n1 ...' })
  assert.deepEqual([read, cmd, tap, shot, screen].map(quickKind), ['read', 'shell', 'phone', 'phoneShot', 'phoneRead'])
  assert.equal(stepLine(tap, toolView(tap)).line, 'Tap [5]')
  assert.equal(stepLine(shot, toolView(shot)).line, 'Screenshot · with other phone steps')
  assert.equal(stepLine(screen, toolView(screen)).line, 'Read screen · WhatsApp · 18 elements · changes only')
  assert.equal(workSummary(['read', 'read', 'shell', 'phoneShot']), '2 reads, 1 command, 1 screenshot')
  assert.deepEqual([999, 3150, 42_000, 125_000, 3_720_000].map(durationText), [null, '3.1 s', '42 s', '2 min 5 s', '1 h 2 min'])
  assert.deepEqual([-5, 9_000, 65_000, 3_725_000].map(elapsedText), ['0s', '9s', '1m 05s', '1h 02m'])
  assert.equal(errorLine('building\nError: missing script\ndone'), 'Error: missing script')
  assert.equal(errorLine('a\nlast'), 'last')
})

test('changed words: a replaced line marks what differs, a rewritten one marks nothing', () => {
  const row = (kind: DiffRow['kind'], t: string): DiffRow => ({ kind, text: t, no: 1, hunk: 0 })
  const rows = [row('del', 'const total = price * 2'), row('add', 'const total = price * qty'), row('del', 'alpha beta'), row('add', 'zzz yyy www')]
  wordMarks([rows[0], rows[1]])
  assert.deepEqual(rows[0].marks, [[22, 23]])
  assert.deepEqual(rows[1].marks, [[22, 25]])
  wordMarks([rows[2], rows[3]])
  assert.equal(rows[2].marks, undefined)
  const p = pieces(rows[1], [{ content: 'const total = price * ', color: '#1' } as any, { content: 'qty', color: '#2' } as any])
  assert.deepEqual(p, [{ text: 'const total = price * ', color: '#1', mark: false }, { text: 'qty', color: '#2', mark: true }])
  assert.deepEqual(pieces(rows[0], null).map((x) => [x.text, x.mark]), [['const total = price * ', false], ['2', true]])
})

test('copied steps: a terminal log, a tail with what was left out, and a runnable list of commands', async () => {
  const { stepLog, tailLines, runText } = await import('./copy.ts')
  const shell = (command: string, output: string | null, exit = 0, status = 'completed'): ToolItem => ({
    type: 'tool', key: command, title: command, kind: 'execute', status, input: JSON.stringify({ command }), output, images: [], diffs: [], exit,
  })
  assert.equal(stepLog(shell('ls -la', 'a\nb', 1, 'failed')), '$ ls -la\na\nb\n(exit 1)')
  const long = Array.from({ length: 50 }, (_, i) => `line ${i + 1}`).join('\n')
  const tail = tailLines(long, 40).split('\n')
  assert.equal(tail[0], '… 10 earlier lines')
  assert.equal(tail.length, 41)
  const read: ToolItem = { type: 'tool', key: 'r', title: 'Read /tmp/x.txt', kind: 'read', status: 'completed', input: JSON.stringify({ path: '/tmp/x.txt' }), output: 'hello', images: [], diffs: [] }
  assert.equal(runText([shell('cd /tmp', null), read, shell('make', 'ok')], false), 'cd /tmp\n# Read /tmp/x.txt\nmake')
  assert.equal(runText([shell('echo a', 'a'), shell('echo b', 'b')], true), '$ echo a\na\n(exit 0)\n\n$ echo b\nb\n(exit 0)')
})
