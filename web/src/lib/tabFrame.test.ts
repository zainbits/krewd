import { test } from 'node:test'
import assert from 'node:assert/strict'
import { canvasSize, parseTabFrame } from './tabFrame.ts'

const message = (head: string, picture: number[]): ArrayBuffer => {
  const json = new TextEncoder().encode(head)
  const out = new Uint8Array(2 + json.length + picture.length)
  out[0] = json.length >> 8
  out[1] = json.length & 0xff
  out.set(json, 2)
  out.set(picture, 2 + json.length)
  return out.buffer
}

test("a frame's head is read and its picture found", () => {
  const f = parseTabFrame(message('{"n":41,"w":1920,"h":993,"view":"vertical","sy":120,"ch":5400,"sharp":true,"mime":"image/webp"}', [9, 8, 7]))!
  assert.deepEqual([f.n, f.w, f.h, f.view, f.sharp, f.mime], [41, 1920, 993, 'vertical', true, 'image/webp'])
  assert.deepEqual([...f.picture], [9, 8, 7])
  assert.equal(parseTabFrame(message('{"n":1,"w":10,"h":10}', [1]))!.mime, 'image/jpeg')
})

test('what is not a frame is not read as one', () => {
  assert.equal(parseTabFrame(new ArrayBuffer(0)), null)
  assert.equal(parseTabFrame(new Uint8Array([0, 5, 1, 2]).buffer), null)  // a head longer than the message
  assert.equal(parseTabFrame(message('{"n":1}', [])), null)  // no picture
  assert.equal(parseTabFrame(message('not json', [1])), null)
})

test('the canvas keeps the size of a full picture whatever size the frames come in', () => {
  assert.deepEqual(canvasSize(1920, 993), { width: 1920, height: 993 })  // the normal window: one pixel each
  assert.deepEqual(canvasSize(412, 915), { width: 865, height: 1920 })  // the phone layout: as tall as a full frame
  assert.equal(canvasSize(0, 0), null)
})
