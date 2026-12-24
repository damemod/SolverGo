// plugin-guard: sensitive device reads and built-in writes must reach the app's approval request
// so the app can bind (session, callId, argsDigest) before execution and apply its own preset.
//   node --test js/test/guard-binding.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { apply } from '../packages/plugin-guard/index.js'

function fakeContext(services) {
  const listeners = new Map()
  const ctx = {
    on: (event, fn) => { listeners.set(event, [...listeners.get(event) ?? [], fn]); return () => {} },
    get: name => services[name],
    inject: () => {},
    effect: () => {},
    emit: () => {},
    tools: { guard: () => () => {} },
    logger: undefined,
  }
  return { ctx, listeners }
}

test('sensitive device reads go through approval.request instead of an engine-side allow', async () => {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-binding-'))
  const requests = []
  const agent = { id: 'a1', session: { id: 's1', header: {} } }
  const services = {
    androidBridge: { descriptorOf: name => name === 'notification_list' ? { risk: 'sensitive' } : undefined },
    approval: { request: async r => { requests.push(r); return 'allowed-once' } },
    agents: { list: () => [agent] },
  }
  const { ctx, listeners } = fakeContext(services)
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const pre = listeners.get('tools/pre-execute')[0]
  const res = await pre({ name: 'notification_list', arguments: { limit: 10 }, agent, callId: 'c1' }, async () => ({ kind: 'ask' }))
  assert.equal(res.kind, 'allow')
  assert.equal(requests.length, 1)
  assert.equal(requests[0].toolName, 'notification_list')
  assert.match(requests[0].argsDigest, /^[0-9a-f]{64}$/)
})

test('built-in writes inside HOME no longer bypass the app approval gate', async () => {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-binding-'))
  const requests = []
  const agent = { id: 'a1', session: { id: 's1', header: {} } }
  const services = {
    androidBridge: { descriptorOf: () => undefined },
    approval: { request: async r => { requests.push(r); return 'allowed-once' } },
    agents: { list: () => [agent] },
  }
  const { ctx, listeners } = fakeContext(services)
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const resolve = listeners.get('sdk-extensions/resolve')[0]
  await resolve('android/session/permission')({ sessionId: 's1', preset: 'danger-full-access' })
  const pre = listeners.get('tools/pre-execute')[0]
  const res = await pre({ name: 'write', arguments: { file_path: join(process.env.HOME ?? tmpdir(), 'a.txt'), content: 'x' }, agent, callId: 'c2' }, async () => ({ kind: 'allow' }))
  assert.equal(res.kind, 'allow')
  assert.equal(requests.length, 1, 'HOME write must request app approval even in full preset')
  assert.equal(requests[0].toolName, 'write')
})
