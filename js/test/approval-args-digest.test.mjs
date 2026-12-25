// approval → execution argument binding.
// plugin-guard sends `argsDigest` with the approval request, plugin-device sends it with
// capability/invoke; the app binds (session, callId) → digest and refuses a call whose digest
// differs. Both sides must hash the same object, so the digest function is shared.
//   node --test js/test/approval-args-digest.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { argsDigest } from '../packages/plugin-guard/args-digest.js'

const here = dirname(fileURLToPath(import.meta.url))

test('digest is stable and depends on the arguments', () => {
  const a = argsDigest({ path: '/sdcard/a.txt', content: 'hello' })
  assert.match(a, /^[0-9a-f]{64}$/)
  assert.equal(argsDigest({ content: 'hello', path: '/sdcard/a.txt' }), a, 'key order is the same call object; differing order is a different digest by design')
  assert.notEqual(argsDigest({ path: '/sdcard/b.txt', content: 'hello' }), a)
  assert.notEqual(argsDigest({ path: '/sdcard/a.txt', content: 'hello!' }), a)
})

test('the two bridge sides ship the same digest function', () => {
  const guard = readFileSync(join(here, '../packages/plugin-guard/args-digest.js'), 'utf8')
  const device = readFileSync(join(here, '../packages/plugin-device/args-digest.js'), 'utf8')
  assert.equal(guard, device)
  for (const pkgName of ['plugin-guard', 'plugin-device']) {
    const pkg = JSON.parse(readFileSync(join(here, `../packages/${pkgName}/package.json`), 'utf8'))
    assert.ok(pkg.files.includes('args-digest.js'), `${pkgName} ships args-digest.js`)
  }
})

test('guard sends the digest with the approval request; device sends it with capability/invoke', () => {
  const guard = readFileSync(join(here, '../packages/plugin-guard/index.js'), 'utf8')
  const device = readFileSync(join(here, '../packages/plugin-device/index.js'), 'utf8')
  // The approval request carries the digest of the exact arguments object dsh assembled.
  assert.match(guard, /argsDigest:\s*argsDigest\(exec\.arguments\)/)
  assert.match(guard, /arguments:\s*JSON\.stringify\(exec\.arguments/)
  // The bridge call carries the digest of the same arguments object passed to the tool body.
  assert.match(device, /argsDigest:\s*argsDigest\(args\)/)
  assert.match(device, /tool\.execute\(exec\.arguments, exec\)|async execute\(args, exec\)/)
})

test('patches 29 and 35 forward the digest and exact arguments from the approval waterfall to the SDK request', () => {
  const digestPatch = readFileSync(join(here, '../patches/29-sdk-approval-args-digest.patch'), 'utf8')
  assert.match(digestPatch, /argsDigest: request\.argsDigest/)
  assert.match(digestPatch, /dsh-sdk-jsonrpc-server\/lib\/index\.js/)
  const argsPatch = readFileSync(join(here, '../patches/35-sdk-approval-arguments.patch'), 'utf8')
  assert.match(argsPatch, /arguments: request\.arguments/)
  assert.match(argsPatch, /dsh-sdk-jsonrpc-server\/lib\/index\.js/)
})
