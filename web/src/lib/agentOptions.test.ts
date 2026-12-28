import { test } from 'node:test'
import assert from 'node:assert/strict'
import type { ConfigOption } from './models'
import { LEGACY_MODE, splitModels, toggleOf, withModes } from './agentOptions.ts'

const list = (...names: string[]) => names.map((name) => ({ value: name.toLowerCase(), name }))
const names = (r: ReturnType<typeof splitModels>) => [r.current.map((c) => c.name), r.older.map((c) => c.name)]
const option = (...choices: [value: string, name: string][]): ConfigOption => ({ id: 'x', name: 'X', options: choices.map(([value, name]) => ({ value, name })) })

test('a model is older when the same one is there in a newer version', () => {
  assert.deepEqual(names(splitModels(list('Default (recommended)', 'Opus 5.6', 'Haiku 5.5', 'Opus 5.5', 'Opus 5', 'Haiku 4.5'))),
    [['Default (recommended)', 'Opus 5.6', 'Haiku 5.5'], ['Opus 5.5', 'Opus 5', 'Haiku 4.5']])
  assert.deepEqual(names(splitModels(list('6.3 Astra', '6.2 Astra', '6.2 Sol', '6 Sol', '6 Luna', '5.6 Luna'))),
    [['6.3 Astra', '6.2 Sol', '6 Luna'], ['6.2 Astra', '6 Sol', '5.6 Luna']])
})
test('versions compare as numbers, wherever the newer one stands', () => {
  assert.deepEqual(names(splitModels(list('Opus 4.9', 'Opus 4.10'))), [['Opus 4.10'], ['Opus 4.9']])
  assert.deepEqual(names(splitModels(list('small', 'big'))), [['small', 'big'], []])
})
test('a variant is a model of its own', () => assert.deepEqual(names(splitModels(list('Opus 5.6', 'Opus 5.5 (1M)'))), [['Opus 5.6', 'Opus 5.5 (1M)'], []]))

test('two choices make a switch, whichever comes first', () => {
  assert.equal(toggleOf(option(['on', 'On'], ['off', 'Off']))?.on.value, 'on')
  assert.equal(toggleOf(option(['off', 'Standard'], ['fast', 'Fast']))?.on.name, 'Fast')
  assert.equal(toggleOf(option(['default', 'Default'], ['plan', 'Plan']))?.on.value, 'plan')
  assert.equal(toggleOf(option(['a', 'A'], ['b', 'B']))?.off.value, 'a')
  assert.equal(toggleOf(option(['a', 'A'], ['b', 'B'], ['c', 'C'])), null)
})

test('the older modes list becomes an option only when the agent has none', () => {
  const modes = [{ id: 'default', name: 'Manual' }]
  assert.deepEqual(withModes([], modes, 'default').map((o) => [o.id, o.current]), [[LEGACY_MODE, 'default']])
  const own = [{ ...option(['a', 'A']), category: 'mode' }]
  assert.equal(withModes(own, modes, 'default'), own)
  assert.deepEqual(withModes([], undefined, null), [])
})
