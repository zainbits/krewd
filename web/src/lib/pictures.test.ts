import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { assignPictures, fileQuote, rehypePictures } from './pictures.ts'
import { Timeline } from './timeline.ts'

const A = '/home/me/outputs/1-board.png'
const B = '/home/me/outputs/2-start.png'
const file = (path: string, size = 10) => ({ path, name: path.split('/').pop()!, size, mime: path.endsWith('.png') ? 'image/png' : 'application/pdf' })
/** The reply as HTML, each group of pictures as [0], [0,1]. */
const html = (text: string, paths = [A, B]) =>
  renderToStaticMarkup(createElement(ReactMarkdown, { remarkPlugins: [remarkGfm], rehypePlugins: [() => rehypePictures(paths)], children: text } as any))
    .replace(/<figure data-pictures="([\d,]+)"><\/figure>/g, '[$1]').replace(/\n/g, '')

test('a path on its own line becomes the picture', () => {
  assert.equal(html(`Two mocks:\n\n**The board**\n${A}\n\n**When you start**\n\`${B}\`\n\n**Defaults**`),
    '<p>Two mocks:</p><p><strong>The board</strong></p>[0]<p><strong>When you start</strong></p>[1]<p><strong>Defaults</strong></p>')
  assert.equal(html(`${A}\n\nthen\n\n![mock](${B})`), '[0]<p>then</p>[1]')
  assert.equal(html(`${A}\n${B}`), '[0,1]')
  assert.equal(html(`before\n~/outputs/1-board.png\nafter`, [A]), '<div><p>before</p>[0]<p>after</p></div>')
})

test('a path in a sentence keeps the text, the picture follows its line or paragraph', () => {
  assert.equal(html(`Board: ${A}\nStart: ${B}.`), `<div><p>Board: ${A}</p>[0]<p>Start: ${B}.</p>[1]</div>`)
  assert.equal(html(`See ${A} for the board.\nIt is new.\n\nNext`, [A]), `<p>See ${A} for the board.It is new.</p>[0]<p>Next</p>`)
  assert.equal(html(`## Board ${A}\n\ntext`, [A]), `<h2>Board ${A}</h2>[0]<p>text</p>`)
})

test('lists, quotes and tables', () => {
  assert.equal(html(`- one: \`${A}\`\n- two\n  - ${B}`), `<ul><li>one: <code>${A}</code>[0]</li><li>two<ul><li>[1]</li></ul></li></ul>`)
  assert.match(html(`| a | b |\n|---|---|\n| x | ${A} |\n\nend`, [A]), /<\/table>\[0\]<p>end<\/p>$/)
  assert.equal(html(`> ${A}`, [A]), '<blockquote>[0]</blockquote>')
})

test('named twice: its own line wins; every picture shows exactly once', () => {
  assert.equal(html(`I made ${A} now.\n\n${A}`, [A]), `<p>I made ${A} now.</p>[0]`)
  assert.equal(html(`${A}\n\n${A}`, [A]), `[0]<p>${A}</p>`)
  assert.equal(html('nothing here', [A]), '<p>nothing here</p>[0]')
  assert.equal(html(`\`\`\`\n${A}\n\`\`\`\n\n${A}x`, [A]), `<pre><code>${A}</code></pre><p>${A}x</p>[0]`)
})

test('a turn gives each picture to the last reply that names it; other files stay under it', () => {
  const pdf = file('/home/me/outputs/plan.pdf')
  const { placed, rest } = assignPictures(
    [{ key: 'r1', text: `Drawing ${A}` }, { key: 'r2', text: `Here:\n${A}\n${pdf.path}\n\`\`\`\ncp ${B} x\n\`\`\`` }], [file(A), file(B), pdf])
  assert.deepEqual([...placed].map(([k, f]) => [k, f.map((x) => x.name)]), [['r2', ['1-board.png']]])
  assert.deepEqual(rest.map((f) => f.name), ['2-start.png', 'plan.pdf'])
  assert.deepEqual(assignPictures([{ key: 'r', text: A }], [file(A, 50 * 1024 * 1024)]).rest.length, 1)
})

test('the timeline: a turn only looks at its own replies', () => {
  const t = new Timeline()
  let seq = 0
  const add = (kind: string, payload: any) => t.apply({ seq: ++seq, kind, payload } as any)
  add('text', { message_id: 'old', role: 'assistant', text: A })
  add('turn_end', { stop_reason: 'end_turn' })
  add('text', { message_id: 'think', role: 'thought', text: `Save to ${B}` })
  add('text', { message_id: 'new', role: 'assistant', text: 'See ' })
  add('text', { message_id: 'new', role: 'assistant', text: B })
  add('turn_end', { stop_reason: 'end_turn', files: [file(A), file(B)] })
  const rows = t.snapshot() as any[]
  assert.deepEqual(rows.map((r) => [r.key, (r.pictures ?? r.files ?? []).map((f: any) => f.name)]),
    [['text-old', []], ['text-think', []], ['text-new', ['2-start.png']], ['files-6', ['1-board.png']]])
  assert.equal(fileQuote(file(A)), `Picture 1-board.png: ${A}`)
})
