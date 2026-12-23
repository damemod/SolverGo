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

test('normalizeDescriptor preserves the C6 execution contract', () => {
  const d = normalizeDescriptor({
    ...base, finality_sink: true, channel: 'shell', preflight_verifiable: true,
    preflight: [{ probe: 'setting', params: { namespace: 'namespace', key: 'key' } }],
    postflight: { probe: 'setting', params: { namespace: 'namespace', key: 'key' }, expect_arg: 'value' },
  })
  assert.equal(d.channel, 'shell')
  assert.equal(d.preflight_verifiable, true)
  assert.deepEqual(d.preflight, [{ probe: 'setting', params: { namespace: 'namespace', key: 'key' } }])
  assert.deepEqual(d.postflight, { probe: 'setting', params: { namespace: 'namespace', key: 'key' }, expect_arg: 'value' })
})

test('normalizeDescriptor fails closed for missing/invalid pre-verification contract', () => {
  const d = normalizeDescriptor({
    ...base, channel: 'not-a-channel', preflight_verifiable: 'yes',
    preflight: [{ probe: 'unknown' }, null], postflight: { probe: 'foreground' },
  })
  assert.equal(d.channel, 'app')
  assert.equal(d.preflight_verifiable, false)
  assert.deepEqual(d.preflight, [])
  assert.equal(d.postflight, null)
})
