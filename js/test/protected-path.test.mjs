// 批次1 受保护路径门（引擎侧 plugin-guard）：结构化文件工具命中隐私目录即 deny，
// 且不因 auto-allow / sensitive 短路绕过；shell 工具不在范围内（诚实标注）。
//   node --test js/test/protected-path.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync } from 'node:fs'
import { homedir, tmpdir } from 'node:os'
import { join } from 'node:path'
import { apply } from '../packages/plugin-guard/index.js'

function fakeContext(cwd) {
  const listeners = new Map()
  const guards = []
  const ctx = {
    on: (event, fn) => { listeners.set(event, [...listeners.get(event) ?? [], fn]); return () => {} },
    // sessionCwd(agent) reads ctx.get('workingDirectory')?.get(agent.session).
    get: k => (k === 'workingDirectory' && cwd !== undefined) ? { get: () => cwd } : undefined,
    inject: () => {},
    effect: () => {},
    emit: () => {},
    tools: { guard: fn => { guards.push(fn); return () => {} } },
    logger: undefined,
  }
  return { ctx, listeners, guards }
}

const ROOTS = ['/storage/emulated/0/DCIM', '/storage/emulated/0/Pictures', '/storage/emulated/0/Android/media'].join('\n')

function setup(cwd, roots = ROOTS) {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-protected-'))
  process.env.DSH_PROTECTED_PATHS = roots
  const { ctx, listeners, guards } = fakeContext(cwd)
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

// --- CodeRabbit PR#8 regressions: ~ expansion, ancestor recursion, omitted path ---
test('~ expansion cannot escape the protected root via ~/..', async () => {
  // A root under homedir() is hit through `~/` AND through `~/../<same basename>` once ~ is
  // expanded the same way dsh's fs layer does. Without expansion, normalizeProtected treats
  // `~` as a literal segment and both paths pass.
  const home = homedir()
  const base = home.split('/').filter(Boolean).pop()
  const roots = [`${home}/private`].join('\n')
  const { pre, allow } = setup(undefined, roots)
  for (const p of ['~/private/secret.txt', `~/${base}/../private/secret.txt`]) {
    const d = await pre({ name: 'read', arguments: { file_path: p }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
    assert.equal(d.kind, 'deny', p)
    assert.equal(d.info?.code, 'PROTECTED_PATH', p)
  }
})

test('grep on an ANCESTOR of a protected root is denied', async () => {
  // ROOTS includes /storage/emulated/0/DCIM; searching /storage/emulated/0 recurses into DCIM.
  const { pre, allow } = setup()
  const d = await pre({ name: 'grep', arguments: { path: '/storage/emulated/0', pattern: 'x' }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.equal(d.kind, 'deny')
  assert.equal(d.info?.code, 'PROTECTED_PATH')
})

test('read on an ancestor is still allowed (no over-blocking)', async () => {
  // read touches exactly one file: /storage/emulated/0/a.txt is NOT inside DCIM and must pass.
  const { pre, allow } = setup()
  const d = await pre({ name: 'read', arguments: { file_path: '/storage/emulated/0/a.txt' }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.equal(d.kind, 'allow')
})

test('glob with omitted path uses session cwd inside a protected root', async () => {
  const { pre, allow } = setup('/storage/emulated/0/DCIM')
  const d = await pre({ name: 'glob', arguments: { pattern: '**/*.jpg' }, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.equal(d.kind, 'deny')
  assert.equal(d.info?.code, 'PROTECTED_PATH')
})

test('read with omitted path stays allowed (no recursion)', async () => {
  const { pre, allow } = setup('/storage/emulated/0/DCIM')
  const d = await pre({ name: 'read', arguments: {}, agent: { id: 'a', session: {} }, callId: 'c' }, allow)
  assert.equal(d.kind, 'allow')
})
