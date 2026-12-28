import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { arrange, assignFiles, clock, fileQuote, fileWords, lookOf, rehypeFileLinks, rehypeFiles } from './handed.ts'
import { Timeline } from './timeline.ts'

const A = '/home/me/outputs/1-board.png'
const B = '/home/me/outputs/2-start.png'
const file = (path: string, size = 10) => ({ path, name: path.split('/').pop()!, size, mime: path.endsWith('.png') ? 'image/png' : 'application/pdf' })
/** The reply as HTML, each group of previews as [0], [0,1]. */
const html = (text: string, paths = [A, B]) =>
  renderToStaticMarkup(createElement(ReactMarkdown, { remarkPlugins: [remarkGfm], rehypePlugins: [() => rehypeFiles(paths)], children: text } as any))
    .replace(/<figure data-files="([\d,]+)"><\/figure>/g, '[$1]').replace(/\n/g, '')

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

test('previews in a row are one group', () => {
  assert.equal(html(`Done:\n\n${A}\n\n\`${B}\`\n\nend`), '<p>Done:</p>[0,1]<p>end</p>')
  assert.equal(html(`See ${A}\n\n${B}`), `<p>See ${A}</p>[0,1]`)
})

test('a list of files is one group', () => {
  const [P, Q] = ['/home/me/outputs/plan.pdf', '/home/me/outputs/app.apk']
  assert.equal(html(`Made:\n\n- ${P}\n- \`${Q}\`\n\nend`, [P, Q]), '<p>Made:</p>[0,1]<p>end</p>')
  assert.equal(html(`- the plan: ${P}\n- the app, ${Q}, is new`, [P, Q]), `<ul><li>the plan: ${P}</li><li>the app, ${Q}, is new</li></ul>[0,1]`)
  // Captions of pictures keep their picture; one file in a list stays in its item.
  assert.equal(html(`- light: ${A}\n- dark: ${B}`), `<ul><li>light: ${A}[0]</li><li>dark: ${B}[1]</li></ul>`)
  assert.equal(html(`- the plan: ${P}\n- nothing`, [P]), `<ul><li>the plan: ${P}[0]</li><li>nothing</li></ul>`)
})

test('other mentions are links that open the file', () => {
  const links = (text: string) => renderToStaticMarkup(createElement(ReactMarkdown, { rehypePlugins: [() => rehypeFileLinks([A, B])], children: text } as any)).replace(/\n/g, '')
  assert.equal(links(`See ${A}, \`${B}\` and ~/outputs/2-start.png.`),
    `<p>See <a data-file="0">${A}</a>, <a data-file="1"><code>${B}</code></a> and <a data-file="1">~/outputs/2-start.png</a>.</p>`)
  assert.equal(links(`\`open ${A}\` [x](${B})\n\n    ${A}`), `<p><code>open ${A}</code> <a href="${B}">x</a></p><pre><code>${A}</code></pre>`)
})

test('what a group shows, and where', () => {
  assert.deepEqual(['a.png', 'a.mp4', 'a.pdf', 'a.html', 'a.md', 'a.csv', 'a.mp3', 'a.apk', 'a.dmg', 'a.xlsx', 'a.zip', 'a'].map((n) => lookOf({ path: '/' + n, name: n, size: 1 } as any)),
    ['picture', 'video', 'pdf', 'page', 'text', 'text', 'sound', 'app', 'file', 'file', 'file', 'file'])
  assert.equal(lookOf({ path: '/a.png', name: 'a.png', size: 50 * 1024 * 1024 } as any), 'file')
  const show = (looks: string) => { const g = arrange(looks.split('').map((c) => ({ v: 'video', a: 'app', s: 'sound' } as any)[c])); return [g.rowsFirst ? 'first' : '', g.rows.join(), g.large, g.tiles.join(), g.more].join('|') }
  assert.equal(show('v'), '||0||0')
  assert.equal(show('vv'), '|||0,1|0')
  assert.equal(show('vvv'), '||0|1,2|0')
  assert.equal(show('vvvvvv'), '|||0,1,2,3,4,5|0')
  assert.equal(show('vvvvvvvv'), '||0|1,2,3|4')
  assert.equal(show('avv'), 'first|0||1,2|0')
  assert.equal(show('vas'), '|1,2|0||0')
  assert.equal(show('aaaaa'), 'first|0,1,2,3,4|||0')
  assert.equal(show('aaaaaaa'), 'first|0,1,2,3|||3')
})

test('the line under a name', () => {
  const words = (name: string, about: any) => fileWords({ path: '/' + name, name, size: 2048 }, about && { path: '/' + name, name, version: '1', ...about })
  assert.equal(words('a.mp4', { seconds: 41.6, size: 9_700_000 }), 'Video · 0:42 · 9.3 MB')
  assert.equal(words('a.pdf', { pages: 1 }), 'PDF · 1 page · 2.0 KB')
  assert.equal(words('a.md', null), 'Markdown · 2.0 KB')
  assert.equal(words('a.html', {}), 'Web page · 2.0 KB')
  assert.equal(words('a.zip', { entries: 12 }), 'ZIP · 12 files · 2.0 KB')
  assert.deepEqual([0, 59.6, 754, 3729].map(clock), ['0:00', '1:00', '12:34', '1:02:09'])
})

test('a turn gives each file to the last reply that names it, and says which each names', () => {
  const pdf = file('/home/me/outputs/plan.pdf')
  const { placed, named, rest } = assignFiles(
    [{ key: 'r1', text: `Drawing ${A}` }, { key: 'r2', text: `Here:\n${A}\n${pdf.path}\n\`\`\`\ncp ${B} x\n\`\`\`` }], [file(A), file(B), pdf])
  const names = (m: Map<string, any[]>) => [...m].map(([k, f]) => [k, f.map((x) => x.name)])
  assert.deepEqual(names(placed), [['r2', ['1-board.png', 'plan.pdf']]])
  assert.deepEqual(names(named), [['r1', ['1-board.png']], ['r2', ['1-board.png', 'plan.pdf']]])
  assert.deepEqual(rest.map((f) => f.name), ['2-start.png'])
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
  assert.deepEqual(rows.map((r) => [r.key, (r.shows ?? r.files ?? []).map((f: any) => f.name)]),
    [['text-old', []], ['text-think', []], ['text-new', ['2-start.png']], ['files-6', ['1-board.png']]])
  assert.equal(fileQuote(file(A)), `Picture 1-board.png: ${A}`)
})
