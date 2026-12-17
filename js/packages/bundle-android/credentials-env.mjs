// Credential transport for the Android launcher (docs/ENGINE-CONTRACT.md §1).
//
// The app hands its stored API keys to the engine through an anonymous pipe
// (DSH_CREDENTIALS_FD), never through the process environment: an AT_SECURE
// process exposes environ to /proc/<pid>/environ and to any plugin that reads
// the engine process's environment. Spawned children are not the concern —
// dsh's scrubbedParentEnv already strips credential-shaped names and DSH_*
// names from every child, including third-party MCP stdio servers.
//
// dsh resolves every credential reference through the `credentials` seam; its
// file-backed provider (dsh-credentials-local) reads process-layer values from
// `ctx.launchEnvironment`. We decorate dsh's own layered snapshot with the refs
// received on the pipe, so the inherited and .env layers keep working, and the
// account's stored grant records are never touched.
import { readFileSync, closeSync } from 'node:fs'

const FD_ENV = 'DSH_CREDENTIALS_FD'
const REF_PATTERN = /^[A-Za-z_][A-Za-z0-9_]*$/

/**
 * Read ref -> value pairs from the pipe the app handed us. Never logs values.
 * @returns {Record<string, string>} empty when no pipe was supplied or it was invalid.
 */
export function readCredentialPipe(env = process.env, io = { read: readFileSync, close: closeSync }) {
  const raw = env[FD_ENV]
  if (raw === undefined || raw === '') return {}
  const fd = Number(raw)
  if (!Number.isSafeInteger(fd) || fd < 0) {
    process.stderr.write(`[bundle-android] ${FD_ENV}=${JSON.stringify(raw)} is not a file descriptor; no credentials supplied\n`)
    return {}
  }
  let text
  try {
    text = io.read(fd, 'utf8')
  } catch (error) {
    process.stderr.write(`[bundle-android] cannot read ${FD_ENV}: ${error?.message ?? error}; no credentials supplied\n`)
    return {}
  } finally {
    try { io.close(fd) } catch {}
  }
  if (typeof text !== 'string' || text === '') return {}
  let parsed
  try {
    parsed = JSON.parse(text)
  } catch {
    process.stderr.write(`[bundle-android] invalid credentials payload on ${FD_ENV}; no credentials supplied\n`)
    return {}
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
    process.stderr.write(`[bundle-android] credentials payload must be a ref->value object; no credentials supplied\n`)
    return {}
  }
  const values = {}
  for (const [ref, value] of Object.entries(parsed)) {
    if (!REF_PATTERN.test(ref)) {
      process.stderr.write(`[bundle-android] ignoring invalid credential ref ${JSON.stringify(ref)}\n`)
      continue
    }
    if (typeof value !== 'string' || value === '') continue // unset refs are simply absent
    values[ref] = value
  }
  return values
}

/**
 * Decorate a LaunchEnvironmentSnapshot with the app's credential refs, presented
 * as process-layer values so credentials-local resolves them from memory. Every
 * other name falls through to dsh's snapshot unchanged (inherited env, project
 * .env, harness-home .env), and the account's record half stays untouched.
 */
export function credentialEnvironment(base, credentials) {
  const refs = credentials ?? {}
  if (Object.keys(refs).length === 0) return base
  const own = ref => Object.prototype.hasOwnProperty.call(refs, ref)
  return {
    get(name) {
      if (own(name)) return { value: refs[name], source: 'process' }
      return base.get(name)
    },
    getFrom(name, sources) {
      if (own(name) && Array.isArray(sources) && sources.includes('process')) return { value: refs[name], source: 'process' }
      return base.getFrom(name, sources)
    },
  }
}
