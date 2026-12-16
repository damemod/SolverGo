// 批次1 受保护路径门（引擎侧 plugin-guard）：结构化文件工具命中隐私目录即 deny，
// 且不因 auto-allow / sensitive 短路绕过；shell 工具不在范围内（诚实标注）。
//   node --test js/test/protected-path.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { apply } from '../packages/plugin-guard/index.js'

function fakeContext() {
  const listeners = new Map()
  const guards = []
  const ctx = {
    on: (event, fn) => { listeners.set(event, [...listeners.get(event) ?? [], fn]); return () => {} },
    get: () => undefined,
    inject: () => {},
    effect: () => {},
    emit: () => {},
    tools: { guard: fn => { guards.push(fn); return () => {} } },
    logger: undefined,
  }
  return { ctx, listeners, guards }
}

const ROOTS = ['/storage/emulated/0/DCIM', '/storage/emulated/0/Pictures', '/storage/emulated/0/Android/media'].join('\n')

function setup() {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-protected-'))
  process.env.DSH_PROTECTED_PATHS = ROOTS
  const { ctx, listeners, guards } = fakeContext()
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const pre = listeners.get('tools/pre-execute')[0]
  const allow = async () => ({ kind: 'allow' })
  return { pre, guards, allow }
}

test('read on a protected path is denied with PROTECTED_PATH', async () => {
  const { pre, allow } = setup()
  const d = await pre({ name: 'read', arguments: { file_path: '/storage/emulated/0/DCIM/secret.jpg' }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.equal(d.kind, 'deny')
  assert.equal(d.info?.code, 'PROTECTED_PATH')
})

test('storage alias and dotdot still hit the protected root', async () => {
  const { pre, allow } = setup()
  for (const p of ['/sdcard/DCIM/a.jpg', '/storage/emulated/0/DCIM/../DCIM/a.jpg', '/mnt/sdcard/Pictures/x.png']) {
    const d = await pre({ name: 'read', arguments: { file_path: p }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
    assert.equal(d.kind, 'deny', p)
  }
})

test('edit / write / glob / grep use their real arg fields', async () => {
  const { pre, allow } = setup()
  const cases = [
    ['edit', { file_path: '/sdcard/DCIM/a.jpg' }],
    ['write', { file_path: '/sdcard/DCIM/new.txt', content: 'x' }],
    ['glob', { path: '/sdcard/Android/media/**' }],
    ['grep', { path: '/sdcard/Pictures', pattern: 'x' }],
    ['read_image', { file_path: '/sdcard/Pictures/p.png' }],
  ]
  for (const [name, args] of cases) {
    const d = await pre({ name, arguments: args, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
    assert.equal(d.kind, 'deny', name)
    assert.equal(d.info?.code, 'PROTECTED_PATH', name)
  }
})

test('Download is not protected by the default list', async () => {
  const { pre, allow } = setup()
  const d = await pre({ name: 'read', arguments: { file_path: '/sdcard/Download/a.pdf' }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.equal(d.kind, 'allow')
})

test('prefix needs a boundary: DCIMX is not DCIM', async () => {
  const { pre, allow } = setup()
  const d = await pre({ name: 'read', arguments: { file_path: '/sdcard/DCIMX/a.jpg' }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.equal(d.kind, 'allow')
})

test('the guard backstop also refuses a protected path, overriding any decision', async () => {
  const { guards } = setup()
  assert.match(guards[0]({ name: 'read', arguments: { file_path: '/sdcard/DCIM/a.jpg' } }) ?? '', /protected privacy folder/)
  assert.equal(guards[0]({ name: 'read', arguments: { file_path: '/sdcard/Download/a.jpg' } }), undefined)
})

test('shell tools are NOT gated (documented bypass ceiling)', async () => {
  const { pre, allow } = setup()
  // bash is not a structured file tool: the gate must not touch it (hardline may still act on dangerous commands).
  const d = await pre({ name: 'bash', arguments: { command: 'cat /sdcard/DCIM/a.jpg' }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.notEqual(d.info?.code, 'PROTECTED_PATH')
})
