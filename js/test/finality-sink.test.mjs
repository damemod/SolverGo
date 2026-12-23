// finality_sink descriptor contract: plugin-device must forward the app's flag unchanged.
//   node --test js/test/finality-sink.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { normalizeDescriptor } from '../packages/plugin-device/index.js'

const base = {
  name: 'adb_shell', group: 'system', description: 'shell on the phone',
  inputSchema: { type: 'object', properties: {} }, risk: 'dangerous', needsUnlock: false,
}

test('normalizeDescriptor preserves finality_sink', () => {
  assert.equal(normalizeDescriptor({ ...base, finality_sink: false }).finality_sink, false)
  assert.equal(normalizeDescriptor({ ...base, finality_sink: true }).finality_sink, true)
  assert.equal(normalizeDescriptor(base).finality_sink, false)
})
