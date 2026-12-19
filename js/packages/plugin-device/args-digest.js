// digest of a call's arguments, shared by plugin-guard (sent with the approval request)
// and plugin-device (sent with capability/invoke), so the app can refuse a bridge call whose
// arguments differ from the ones the user approved. SHA-256 over canonical JSON (object keys
// sorted recursively), so an equivalent object always hashes the same on both sides.
import { createHash } from 'node:crypto'

function canonical(value) {
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`
  if (value !== null && typeof value === 'object') {
    const keys = Object.keys(value).filter(k => value[k] !== undefined).sort()
    return `{${keys.map(k => `${JSON.stringify(k)}:${canonical(value[k])}`).join(',')}}`
  }
  return JSON.stringify(value) ?? 'null'
}

export function argsDigest(args) {
  let text
  try { text = canonical(args ?? {}) } catch { text = '' }
  return createHash('sha256').update(text).digest('hex')
}
