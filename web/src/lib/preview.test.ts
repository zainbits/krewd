import assert from 'node:assert/strict'
import { test } from 'node:test'
import { hasScripts } from './preview.ts'

test('a page with scripts is told from one without', () => {
  for (const html of ['<script>go()</script>', '<SCRIPT src="a.js"></SCRIPT>', '<button onclick="go()">Go</button>', '<b\nonLoad = "x">', '<a href="javascript:go()">Go</a>'])
    assert.equal(hasScripts(html), true, html)
  for (const html of ['<p>Turn it on, then wait</p>', '<p>A script for a play</p>', '<style>.on{color:red}</style>'])
    assert.equal(hasScripts(html), false, html)
})
