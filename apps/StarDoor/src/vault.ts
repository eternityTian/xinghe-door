import { Buffer, crypto, files, storage, TextDecoder, TextEncoder } from 'rapp'
import { xchacha20poly1305 } from '@noble/ciphers/chacha.js'
import { validGrant, type Grant } from './cloud'

// The file and storage belong to the same RApp sandbox, not a hardware keystore.
// A copy of storage alone must never be sufficient to recover a token.
const keyFile = '/data/door-cloud-v1.key'
const slot = 'door.cloud.sealed.v1'
const aad = new TextEncoder().encode(slot)
const saveError = '无法安全保存授权，请重新验证'

// Serialize disk operations from both scenes. A pending change invalidates
// in-flight reads immediately, even if a delete subsequently fails.
let tail = Promise.resolve()
let revision = 0
let blocked = false
function serial<T>(operation: () => Promise<T>): Promise<T> {
  const next = tail.then(operation)
  tail = next.then(() => {}, () => {})
  return next
}

async function erase() {
  let failed = false
  try { await storage.remove(slot) } catch { failed = true }
  try { await files.promises.rm(keyFile, { force: true }) } catch {
    if (failed) {
      // Both deletes failed. Invalidate at least one half if writes still work.
      try { await storage.set(slot, null) } catch {
        try { await files.promises.writeFileAtomic(keyFile, new Uint8Array(0)) } catch { /* report below */ }
      }
    }
    failed = true
  }
  if (failed) throw new Error('未能完整清除本机授权，请重试')
}

async function load(): Promise<{ grant: Grant, binding: string } | null> {
  const record = await storage.get(slot)
  if (typeof record !== 'string' || record.length > 16500 || record[48] !== '.') return null
  const binding = record.slice(0, 48)
  const body = record.slice(49)
  if (!/^[0-9a-f]{48}$/.test(binding) || body.length < 32 || body.length % 2 || !/^[0-9a-f]+$/.test(body)) return null

  const key = await files.promises.readFile(keyFile)
  let plain: Uint8Array | undefined
  try {
    if (key.length !== 32) return null
    const cipher = xchacha20poly1305(key, Buffer.from(binding, 'hex'), aad)
    plain = cipher.decrypt(Buffer.from(body, 'hex'))
    const grant: unknown = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(plain))
    return validGrant(grant) ? { grant, binding } : null
  } finally {
    key.fill(0)
    plain?.fill(0)
  }
}

export function readGrant(): Promise<{ grant: Grant, binding: string } | null> {
  const start = revision
  return serial(async () => {
    if (blocked || start !== revision) return null
    try {
      const saved = await load()
      return start === revision ? saved : null
    } catch { return null }
  })
}

export function clearGrant(): Promise<void> {
  revision++
  blocked = true
  return serial(erase)
}

export function sealGrant(grant: Grant): Promise<string> {
  const copy = { ...grant }
  const start = ++revision
  blocked = true
  return serial(async () => {
    let key: Uint8Array | undefined
    let plain: Uint8Array | undefined
    try {
      // Unpublish before replacing the file. A crash between writes leaves no
      // readable grant, and the new key cannot authenticate an older record.
      await storage.remove(slot)
      if (!validGrant(copy) || start !== revision) throw new Error(saveError)
      key = crypto.randomBytes(32)
      const nonce = crypto.randomBytes(24)
      const binding = nonce.toString('hex')
      plain = new TextEncoder().encode(JSON.stringify(copy))
      const encrypted = xchacha20poly1305(key, nonce, aad).encrypt(plain)
      await files.promises.writeFileAtomic(keyFile, key)
      await storage.set(slot, binding + '.' + Buffer.from(encrypted).toString('hex'))
      const saved = await load()
      if (start !== revision || saved?.binding !== binding) throw new Error(saveError)
      blocked = false
      return binding
    } catch {
      await erase().catch(() => {})
      throw new Error(saveError)
    } finally {
      key?.fill(0)
      plain?.fill(0)
    }
  })
}
