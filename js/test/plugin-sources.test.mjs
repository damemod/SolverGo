// Intent tests for local plugin archive stability and profile self-heal.
// Run with: node --test js/test/plugin-sources.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, writeFileSync, readFileSync, existsSync, mkdirSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { basename, join, resolve } from 'node:path'
import { createHash } from 'node:crypto'
import { stableSourcePath, pruneSources, stripBrokenFileRefs } from '../packages/plugin-extensions/plugin-sources.js'

const ROOT = mkdtempSync(join(tmpdir(), 'plugin-sources-test-'))
const SOURCE_DIR = join(ROOT, 'dsh-home', 'plugin-sources')
mkdirSync(SOURCE_DIR, { recursive: true })
test.after(() => rmSync(ROOT, { recursive: true, force: true }))

const bytesOf = (name, version) => Buffer.from(`tgz:${name}@${version}`)
function makeProject(dir, deps, lock) {
  mkdirSync(dir, { recursive: true })
  writeFileSync(join(dir, 'package.json'), JSON.stringify({ name: 'p', version: '1.0.0', dependencies: deps }))
  if (lock !== undefined) writeFileSync(join(dir, 'pnpm-lock.yaml'), lock)
}
function writeManifest(dir, manifest, lock) {
  mkdirSync(dir, { recursive: true })
  writeFileSync(join(dir, 'package.json'), JSON.stringify(manifest, null, 2) + '\n')
  if (lock !== undefined) writeFileSync(join(dir, 'pnpm-lock.yaml'), lock)
}

test('stableSourcePath keeps archives in the stable dir, named by content hash', () => {
  const bytes = bytesOf('@scope/plugin', '0.3.0')
  const p = stableSourcePath(SOURCE_DIR, '@scope/plugin', '0.3.0', bytes)
  const digest = createHash('sha256').update(bytes).digest('hex').slice(0, 12)
  const file = basename(p)
  assert.ok(p.startsWith(SOURCE_DIR))
  assert.ok(p.includes('plugin') && p.includes('0.3.0') && p.includes(digest))
  // File name itself must be safe: no path separators, no dot-dot, one archive suffix.
  assert.equal(file.split(/[\\/]/).length, 1)
  assert.ok(!file.includes('..'))
  assert.ok(file.endsWith('.tgz'))
  assert.ok(file.includes('@scope') || file.includes('scope'))
})

test('stableSourcePath is content-addressed: same name and version, different bytes, different files', () => {
  const a = bytesOf('@scope/plugin', '0.3.0')
  const b = Buffer.from('different-content')
  const pa = stableSourcePath(SOURCE_DIR, '@scope/plugin', '0.3.0', a)
  const pb = stableSourcePath(SOURCE_DIR, '@scope/plugin', '0.3.0', b)
  assert.notEqual(pa, pb)
  writeFileSync(pa, a)
  writeFileSync(pb, b)
  assert.deepEqual(readFileSync(pa), a)
  assert.deepEqual(readFileSync(pb), b)
})

test('a stable archive survives deletion of the original cache file', () => {
  const bytes = bytesOf('@scope/plugin', '0.3.0')
  // Simulate the install flow a profile is exposed to: the pick is staged in the
  // app cache, then copied into the stable dir. Clearing the cache (as the OS may
  // do at any time) must not touch the stable copy.
  const cacheDir = join(ROOT, 'cache')
  mkdirSync(cacheDir, { recursive: true })
  const cache = join(cacheDir, 'picked.tgz')
  writeFileSync(cache, bytes)
  const stable = stableSourcePath(SOURCE_DIR, '@scope/plugin', '0.3.0', bytes)
  writeFileSync(stable, readFileSync(cache))
  rmSync(cache)
  assert.equal(existsSync(cache), false)
  assert.equal(existsSync(stable), true)
  assert.deepEqual(readFileSync(stable), bytes)
})

test('pruneSources removes an unreferenced archive but keeps a referenced one', () => {
  const keep = stableSourcePath(SOURCE_DIR, 'keep', '1.0.0', bytesOf('keep', '1.0.0'))
  const drop = stableSourcePath(SOURCE_DIR, 'drop', '1.0.0', bytesOf('drop', '1.0.0'))
  writeFileSync(keep, 'keep'); writeFileSync(drop, 'drop')
  const proj = join(ROOT, 'in-use')
  makeProject(proj, { keep: `file:${keep}` })
  const removed = pruneSources(SOURCE_DIR, [proj])
  assert.equal(existsSync(keep), true)
  assert.equal(existsSync(drop), false)
  assert.ok(removed.includes(basename(drop)))
  assert.ok(!removed.includes(basename(keep)))
})

test('pruneSources keeps an archive referenced by a second project', () => {
  const shared = stableSourcePath(SOURCE_DIR, 'shared', '1.0.0', bytesOf('shared', '1.0.0'))
  writeFileSync(shared, 'shared')
  const a = join(ROOT, 'project-a'), b = join(ROOT, 'project-b')
  makeProject(a, {})
  makeProject(b, { shared: `file:${shared}` })
  pruneSources(SOURCE_DIR, [a, b]) // callers must pass every project that can reference sources
  assert.equal(existsSync(shared), true)
})

test('pruneSources resolves platform-native absolute file: paths', () => {
  const source = stableSourcePath(SOURCE_DIR, 'native', '1.0.0', bytesOf('native', '1.0.0'))
  writeFileSync(source, 'native')
  const proj = join(ROOT, 'slash')
  // pnpm may persist the spec with forward slashes even on Windows; separators
  // must not cause the stable archive to be treated as unreferenced.
  makeProject(proj, { native: `file:${source.replace(/\\/g, '/')}` })
  pruneSources(SOURCE_DIR, [proj])
  assert.equal(existsSync(source), true)
})

test('stripBrokenFileRefs removes a dead file: dep and its pnpm v9 lock blocks', () => {
  const proj = join(ROOT, 'broken')
  const gone = resolve(ROOT, 'gone.tgz')
  const lock = [
    "lockfileVersion: '9.0'",
    'importers:',
    '  .:',
    '    dependencies:',
    '      broken:',
    `        specifier: file:${gone}`,
    `        version: file:${gone}`,
    '      keep:',
    '        specifier: 7.0.0',
    '        version: 7.0.0',
    'packages:',
    `  file:${gone}:`,
    '    resolution: {integrity: sha512-broken}',
    '  keep@7.0.0:',
    '    resolution: {integrity: sha512-keep}',
    'snapshots:',
    `  file:${gone}: {}`,
    '  keep@7.0.0: {}',
    '',
  ].join('\n')
  makeProject(proj, { broken: `file:${gone}`, keep: '7.0.0' }, lock)

  const removed = stripBrokenFileRefs(proj)
  const manifest = JSON.parse(readFileSync(join(proj, 'package.json'), 'utf8'))
  const after = readFileSync(join(proj, 'pnpm-lock.yaml'), 'utf8')

  assert.deepEqual(removed, ['broken'])
  assert.equal(manifest.dependencies.broken, undefined)
  assert.equal(manifest.dependencies.keep, '7.0.0')
  assert.equal(after.includes('file:' + gone), false, 'dead file: entries (importers, packages, snapshots) must leave the lock')
  assert.ok(after.includes('keep:') && after.includes('keep@7.0.0'), 'healthy dep must survive')
})

test('stripBrokenFileRefs cleans dead file: deps in optional and dev dependencies too', () => {
  const proj = join(ROOT, 'multi')
  const alive = join(ROOT, 'alive.tgz')
  const goneOpt = join(ROOT, 'gone-opt.tgz')
  const goneDev = join(ROOT, 'gone-dev.tgz')
  writeFileSync(alive, 'ok')
  writeManifest(proj, {
    name: 'p', version: '1.0.0',
    dependencies: { alive: `file:${alive}` },
    optionalDependencies: { opt: `file:${goneOpt}` },
    devDependencies: { dev: `file:${goneDev}` },
  })

  const removed = stripBrokenFileRefs(proj)
  const after = JSON.parse(readFileSync(join(proj, 'package.json'), 'utf8'))
  assert.deepEqual(removed.sort(), ['dev', 'opt'])
  assert.equal(after.dependencies.alive, `file:${alive}`)
  assert.equal(after.optionalDependencies.opt, undefined)
  assert.equal(after.devDependencies.dev, undefined)
})

test('stripBrokenFileRefs keeps a file: dep whose path has URL-encoded spaces', () => {
  const proj = join(ROOT, 'spaced')
  const spaced = join(ROOT, 'my plugin.tgz')
  writeFileSync(spaced, 'ok')
  // pnpm URL-encodes spaces in the spec; the broken-check must decode before stat.
  const encoded = spaced.replaceAll(' ', '%20')
  writeManifest(proj, { name: 'p', version: '1.0.0', dependencies: { spaced: `file:${encoded}` } })

  assert.deepEqual(stripBrokenFileRefs(proj), [])
  const after = JSON.parse(readFileSync(join(proj, 'package.json'), 'utf8'))
  assert.equal(after.dependencies.spaced, `file:${encoded}`)
})

test('stripBrokenFileRefs leaves a valid file: dep and npm dep untouched', () => {
  const proj = join(ROOT, 'valid')
  const present = join(ROOT, 'present.tgz')
  writeFileSync(present, 'ok')
  makeProject(proj, { local: `file:${present}`, isNumber: '7.0.0' },
    `dependencies:\n  local:\n    specifier: file:${present}\n  isNumber:\n    specifier: 7.0.0\n`)
  assert.deepEqual(stripBrokenFileRefs(proj), [])
  assert.equal(JSON.parse(readFileSync(join(proj, 'package.json'), 'utf8')).dependencies.local, `file:${present}`)
})

test('stripBrokenFileRefs is a no-op without a package.json', () => {
  assert.deepEqual(stripBrokenFileRefs(join(ROOT, 'missing')), [])
})