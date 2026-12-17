// node --test js/test/credentials-env.test.mjs
// Credential pipe transport: keys reach the engine through DSH_CREDENTIALS_FD, never through environ.
// These are pure-function tests (no stage build): readCredentialPipe takes injected IO, and
// credentialEnvironment decorates a fake LaunchEnvironmentSnapshot.
import test from 'node:test'
import assert from 'node:assert/strict'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { dirname, join, resolve } from 'node:path'

const HERE = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const { readCredentialPipe, credentialEnvironment } = await import(
  pathToFileURL(join(HERE, 'packages/bundle-android/credentials-env.mjs')).href
)

const FD = 'DSH_CREDENTIALS_FD'

function io(text, failing = false) {
  let closed = -1
  return {
    closed: () => closed,
    impl: {
      read: () => { if (failing) throw new Error('EBADF'); return text },
      close: (fd) => { closed = fd },
    },
  }
}

test('no pipe -> no credentials, no IO', () => {
  const f = io('')
  assert.deepEqual(readCredentialPipe({}, f.impl), {})
  assert.equal(f.closed(), -1)
  const empty = io('')
  assert.deepEqual(readCredentialPipe({ [FD]: '' }, empty.impl), {})
  assert.equal(empty.closed(), -1)
})

test('reads ref->value pairs from the pipe and closes the fd', () => {
  const f = io(JSON.stringify({
    DEEPSEEK_API_KEY: 'sk-test',
    DSH_ANDROID_KEY_OPENAI: 'sk-openai',
    DSH_ANDROID_HDR_OPENAI_X_KEY: 'hdr',
  }))
  const got = readCredentialPipe({ [FD]: '7' }, f.impl)
  assert.deepEqual(got, {
    DEEPSEEK_API_KEY: 'sk-test',
    DSH_ANDROID_KEY_OPENAI: 'sk-openai',
    DSH_ANDROID_HDR_OPENAI_X_KEY: 'hdr',
  })
  assert.equal(f.closed(), 7)
})

test('closes the fd even when the read fails', () => {
  const f = io('', true)
  assert.deepEqual(readCredentialPipe({ [FD]: '9' }, f.impl), {})
  assert.equal(f.closed(), 9)
})

test('malformed payloads never throw and never yield credentials', () => {
  for (const text of ['not json', '[]', 'null', '"a string"', '42']) {
    const f = io(text)
    assert.deepEqual(readCredentialPipe({ [FD]: '3' }, f.impl), {}, `payload ${text}`)
  }
})

test('a non-numeric fd is rejected without IO', () => {
  const f = io('{}')
  assert.deepEqual(readCredentialPipe({ [FD]: 'not-a-fd' }, f.impl), {})
  assert.equal(f.closed(), -1)
})

test('invalid ref names, non-string and empty values are dropped', () => {
  const f = io(JSON.stringify({
    'bad-ref': 'x',
    '1LEADING_DIGIT': 'x',
    VALID_REF: 'value',
    EMPTY: '',
    NUMBER: 7,
  }))
  const got = readCredentialPipe({ [FD]: '4' }, f.impl)
  assert.deepEqual(got, { VALID_REF: 'value' })
})

test('credentialEnvironment overlays refs as process layer, rest falls through', () => {
  const base = {
    get: (name) => name === 'HOME' ? { value: '/home', source: 'process' } : undefined,
    getFrom: (name, sources) => {
      const entry = name === 'HOME' && sources.includes('process') ? { value: '/home', source: 'process' } : undefined
      return entry
    },
  }
  const decorated = credentialEnvironment(base, { DEEPSEEK_API_KEY: 'sk-1' })
  assert.deepEqual(decorated.get('DEEPSEEK_API_KEY'), { value: 'sk-1', source: 'process' })
  assert.deepEqual(decorated.get('HOME'), { value: '/home', source: 'process' })
  assert.equal(decorated.get('MISSING'), undefined)
  assert.deepEqual(decorated.getFrom('DEEPSEEK_API_KEY', ['process']), { value: 'sk-1', source: 'process' })
  // A credential ref is unreachable when the caller excludes the process layer.
  assert.equal(decorated.getFrom('DEEPSEEK_API_KEY', ['project-env', 'user-env']), undefined)
  assert.deepEqual(decorated.getFrom('HOME', ['process']), { value: '/home', source: 'process' })
})

test('credentialEnvironment with no refs returns the base snapshot unchanged', () => {
  const base = { get: () => undefined, getFrom: () => undefined }
  assert.strictEqual(credentialEnvironment(base, {}), base)
  assert.strictEqual(credentialEnvironment(base), base)
})
