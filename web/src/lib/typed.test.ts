import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { remarkTyped, typedMarkdown } from './typed.ts'

const names = { nameOf: (kind: string, n: number) => `${kind}${n}.txt` }
/** The message as HTML: refs as {file:0}, a kept indent as dots. */
const html = (text: string) =>
  renderToStaticMarkup(createElement(ReactMarkdown, { remarkPlugins: [remarkGfm, [remarkTyped, names]], children: typedMarkdown(text) } as any))
    .replace(/<span data-ref="([^"]+)"><\/span>/g, '{$1}')
    .replace(/<span class="indent"><span class="indent">( *)<\/span><\/span>/g, (_, s) => '.'.repeat(s.length))
    .replace(/<br\/>\n?/g, '|').replace(/>\n+/g, '>').replace(/\n+</g, '<')

test('Markdown shows as Markdown', () => {
  assert.equal(html('**Bold**, *it* and `code`'), '<p><strong>Bold</strong>, <em>it</em> and <code>code</code></p>')
  assert.equal(html('# Title\ntext'), '<h1>Title</h1><p>text</p>')
  assert.equal(html('```js\nlet a\n  = 1\n```\nafter'), '<pre><code class="language-js">let a\n  = 1</code></pre><p>after</p>')
  assert.match(html('| a | b |\n|---|---|\n| 1 | 2 |'), /<table>.*<td>1<\/td><td>2<\/td>/)
})

test('lines stay the lines that were typed', () => {
  assert.equal(html('one\ntwo\n\nthree'), '<p>one|two</p><p>three</p>')
  assert.equal(html('**a**\n**b**'), '<p><strong>a</strong>|<strong>b</strong></p>')
  assert.equal(html('if x:\n    go()\n\n\tstop()'), '<p>if x:|....go()</p><p>....stop()</p>')
  assert.equal(html('C:\\dir\\\nnext'), '<p>C:\\dir\\|next</p>')
})

test('a line under a list or a quote is its own', () => {
  assert.equal(html('- a\n- b\nthen this'), '<ul><li>a</li><li>b</li></ul><p>then this</p>')
  assert.equal(html('> they said\nmy answer'), '<blockquote><p>they said</p></blockquote><p>my answer</p>')
  assert.equal(html('- a\n  more\n  - in\n- b'), '<ul><li>a|more<ul><li>in</li></ul></li><li>b</li></ul>')
  assert.equal(html('    - a\n      - in'), '<ul><li>a<ul><li>in</li></ul></li></ul>')
  assert.equal(html('Rest:\n5. five\n6. six'), '<p>Rest:</p><ol start="5"><li>five</li><li>six</li></ol>')
})

test('nothing typed turns into something else or vanishes', () => {
  assert.equal(html('a line\n---\nnext'), '<p>a line</p><hr/><p>next</p>')
  assert.equal(html('a\n==='), '<p>a</p><p>===</p>')
  assert.equal(html('[note]: call back'), '<p>[note]: call back</p>')
  assert.equal(html('#'), '<p>#</p>')
  assert.equal(html('<div>\n  <b>x</b>\n</div>'), '<p>&lt;div&gt;|..&lt;b&gt;x&lt;/b&gt;|&lt;/div&gt;</p>')
  assert.equal(html('use <b>this</b>'), '<p>use &lt;b&gt;this&lt;/b&gt;</p>')
})

test('files and chats show where they were placed', () => {
  assert.equal(html('see [[file:0]] and **[[chat:1]]**\n[[file:1]]'), '<p>see {file:0} and <strong>{chat:1}</strong>|{file:1}</p>')
  assert.equal(html('- [[file:0]]'), '<ul><li>{file:0}</li></ul>')
  assert.equal(html('```\ncat [[file:0]]\n```'), '<pre><code>cat file0.txt</code></pre><p>{file:0}</p>')
})
