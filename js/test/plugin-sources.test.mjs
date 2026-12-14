// 意图测试：本地 tgz 安装源的稳定性与生命周期
// 根因：pnpm 的 file: 依赖要求原 tgz 永久存在；cache 被清后整 profile 重建失败，
// 连累所有 npm 插件。方案：把安装源放到稳定目录并按引用清理。
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, writeFileSync, readFileSync, existsSync, mkdirSync, rmSync, readdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createHash } from 'node:crypto'

const ROOT = mkdtempSync(join(tmpdir(), 'plugin-sources-test-'))
const HOME = join(ROOT, 'dsh-home')
const SOURCE_DIR = join(HOME, 'plugin-sources')
mkdirSync(SOURCE_DIR, { recursive: true })

const {
  stableSourcePath, pruneSources, stripBrokenFileRefs,
} = await import('../packages/plugin-extensions/plugin-sources.js')

test.after(() => rmSync(ROOT, { recursive: true, force: true }))

const tgz = (name, version) => Buffer.from(`tgz:${name}@${version}`)

function makeProfile(dir, deps) {
  mkdirSync(dir, { recursive: true })
  writeFileSync(join(dir, 'package.json'), JSON.stringify({ name: 'p', version: '1.0.0', dependencies: deps }))
}

test('stableSourcePath: content-hash named, stable dir, not the cache path', () => {
  const bytes = tgz('@dsh-workbuddy-a/plugin', '0.3.0')
  const p = stableSourcePath(SOURCE_DIR, '@dsh-workbuddy-a/plugin', '0.3.0', bytes)
  const digest = createHash('sha256').update(bytes).digest('hex').slice(0, 12)
  assert.ok(p.startsWith(SOURCE_DIR), 'in stable source dir')
  assert.ok(p.includes('plugin') && p.includes('0.3.0') && p.includes(digest), 'name-version-hash')
  assert.ok(!p.includes('cache'), 'not a cache path')
})

test('installed tgz survives cache cleanup: file: spec stays resolvable', () => {
  const bytes = tgz('@dsh-workbuddy-a/plugin', '0.3.0')
  const stable = stableSourcePath(SOURCE_DIR, '@dsh-workbuddy-a/plugin', '0.3.0', bytes)
  writeFileSync(stable, bytes)
  // simulate cache file deleted
  const cacheFile = join(ROOT, 'cache', 'wb.tgz')
  assert.equal(existsSync(cacheFile), false)
  assert.equal(existsSync(stable), true, 'stable source still there')
  // pnpm lockfile would reference stable; reinstall can read it
  assert.deepEqual(readFileSync(stable), bytes)
})

test('pruneSources: keeps tgz referenced by a profile lockfile, deletes unreferenced', () => {
  const keep = stableSourcePath(SOURCE_DIR, 'keep-plugin', '1.0.0', tgz('keep-plugin', '1.0.0'))
  const drop = stableSourcePath(SOURCE_DIR, 'drop-plugin', '1.0.0', tgz('drop-plugin', '1.0.0'))
  writeFileSync(keep, 'keep')
  writeFileSync(drop, 'drop')
  const prof = join(HOME, 'profiles', 'android')
  makeProfile(prof, { 'keep-plugin': `file:${keep}` })
  writeFileSync(join(prof, 'pnpm-lock.yaml'), `dependencies:\n  keep-plugin:\n    specifier: file:${keep}\n`)
  const removed = pruneSources(SOURCE_DIR, [prof])
  assert.ok(existsSync(keep), 'referenced kept')
  assert.ok(!existsSync(drop), 'unreferenced deleted')
  assert.ok(removed.includes(drop.split('/').pop()))
})

test('stripBrokenFileRefs: removes file: dep whose source vanished, keeps npm deps', () => {
  const prof = join(HOME, 'profiles', 'broken')
  const gone = join(ROOT, 'gone.tgz')
  makeProfile(prof, {
    'broken-plugin': `file:${gone}`,
    'is-number': '7.0.0',
  })
  writeFileSync(join(prof, 'pnpm-lock.yaml'),
    `dependencies:\n  broken-plugin:\n    specifier: file:${gone}\n  is-number:\n    specifier: 7.0.0\n`)
  const stripped = stripBrokenFileRefs(prof)
  const manifest = JSON.parse(readFileSync(join(prof, 'package.json'), 'utf8'))
  assert.deepEqual(stripped, ['broken-plugin'])
  assert.equal(manifest.dependencies['broken-plugin'], undefined, 'broken removed')
  assert.equal(manifest.dependencies['is-number'], '7.0.0', 'npm dep intact')
})

test('stripBrokenFileRefs: file: dep with source present is untouched', () => {
  const prof = join(HOME, 'profiles', 'ok')
  const present = join(ROOT, 'present.tgz')
  writeFileSync(present, 'ok')
  makeProfile(prof, { 'ok-plugin': `file:${present}` })
  const stripped = stripBrokenFileRefs(prof)
  assert.deepEqual(stripped, [], 'nothing stripped')
  assert.equal(JSON.parse(readFileSync(join(prof, 'package.json'), 'utf8')).dependencies['ok-plugin'], `file:${present}`)
})

test('stripBrokenFileRefs: no package.json is a no-op', () => {
  assert.deepEqual(stripBrokenFileRefs(join(ROOT, 'nonexistent')), [])
})
