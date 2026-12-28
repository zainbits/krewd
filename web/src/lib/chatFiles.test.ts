import { test } from 'node:test'
import assert from 'node:assert/strict'
import { countWords, fileKind, hasPicture, masonry, tileShape, typeName } from './chatFiles.ts'

// The same cases as the app's ChatFilesTest.kt.
test('a file by its name', () => {
  const cases: [string, string, string][] = [
    ['krewd-0.71.0.apk', 'app', 'APK'], ['Shot.PNG', 'picture', 'PNG'], ['week.md', 'text', 'MD'], ['report.pdf', 'pdf', 'PDF'],
    ['page.html', 'page', 'HTML'], ['costs.xlsx', 'table', 'XLSX'], ['film.mp4', 'video', 'MP4'], ['voice.mp3', 'sound', 'MP3'],
    ['source.tar.gz', 'archive', 'GZ'], ['part.step', 'other', 'STEP'], ['Makefile', 'other', 'File'], ['.hidden', 'other', 'File'], ['v1.2 notes', 'other', 'File'],
  ]
  for (const [name, kind, type] of cases) assert.deepEqual([fileKind(name), typeName(name)], [kind, type], name)
})

test('a tile keeps the shape of its picture, within reason', () => {
  assert.equal(tileShape({ width: 1000, height: 500 }), 0.5)
  assert.equal(tileShape({ width: 1080, height: 9000 }), 1.8)
  assert.equal(tileShape({ width: 4000, height: 100 }), 0.45)
  assert.equal(tileShape({}), 1)
  assert.deepEqual(['a.mp4', 'a.pdf', 'a.html', 'a.png', 'a.md'].map((name) => [tileShape({ name }), hasPicture(name)]), [[0.5625, true], [1.3, true], [1.25, true], [1, true], [1, false]])
})

test('each tile goes to the shortest column', () => {
  assert.deepEqual(masonry([2, 1, 1, 1, 0.5], 2), [[0, 3], [1, 2, 4]])
  assert.deepEqual(masonry([1, 1, 1], 3), [[0], [1], [2]])
  assert.deepEqual(masonry([1, 1], 0), [[0, 1]])
})

test('how many', () => {
  assert.deepEqual([countWords(1, 1), countWords(12, 12), countWords(500, 730)], ['1 file', '12 files', 'the newest 500 of 730 files'])
})
