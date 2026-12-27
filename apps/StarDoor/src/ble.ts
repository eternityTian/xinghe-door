import { Buffer, crypto, files, storage, TextDecoder, TextEncoder } from 'rapp'
import { xchacha20poly1305 } from '@noble/ciphers/chacha.js'
import { authenticate, checkKeyType, integer, Problem, safeMessage, selectKey,
  type Login, type Ticket } from './cloud'

export type BleLease = {
  alias: string, lockId: number, keyId: number, mac: string, start: number, end: number,
  issued: number, expiresAt: number, lockData: string
}
export type BleEnrollment = {lease: BleLease, clientId: string, accessToken: string, tokenExpiresAt: number}
export type BleInfo = {binding: string, alias: string, mac: string, expiresAt: number, end: number}
type RecordData = BleEnrollment & {binding: string}

const refresh = 4 * 3600000
const lifetime = 24 * 3600000
const login = '请重新登录并验证蓝牙钥匙'
const expired = '蓝牙钥匙缓存已过期，请联网更新'
const invalid = '钥匙无效或授权已变化，请重新验证'
const rollback = '手机时间已回拨，请校时后重新验证'
const cancelled = '蓝牙钥匙核验已取消或超时'
const storageError = '蓝牙钥匙保存失败，请重新验证'
const checked = new WeakSet<BleEnrollment>()

function requireKey(condition: unknown, hint = invalid): asserts condition {
  if (!condition) throw new Problem(hint, 'revoked')
}

// A BLE key is independent of remoteEnable, the gateway and the network-mode token.
async function fetchLease(ticket: Ticket, signal: AbortSignal, previous?: BleLease): Promise<BleLease> {
  const issued = Date.now()
  const lease = await selectKey(ticket, signal, (row, keyId) => {
    try {
      requireKey(integer(row.keyStatus) === 110401, '电子钥匙已失效，请核对授权')
      requireKey(integer(row.userType) === 110302 && integer(row.keyRight) === 1,
        '蓝牙方式需要限期授权管理员钥匙')
      checkKeyType(row)
      const start = integer(row.startDate), end = integer(row.endDate), lockId = integer(row.lockId)
      requireKey(lockId > 0 && lockId <= 2147483647 && keyId <= 2147483647)
      requireKey(start > 0 && start <= issued && issued < end && end <= 253402271999999,
        '蓝牙钥匙不在有效期内')
      const mac = typeof row.lockMac === 'string' ? row.lockMac.toUpperCase() : ''
      requireKey(/^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(mac) &&
        mac !== '00:00:00:00:00:00' && mac !== 'FF:FF:FF:FF:FF:FF', '缺少有效蓝牙地址')
      if (previous) requireKey(lockId === previous.lockId && keyId === previous.keyId &&
        mac === previous.mac && end <= previous.end)
      const lockData = row.lockData
      requireKey(typeof lockData === 'string' && lockData.trim() && lockData.length <= 65536 &&
        Buffer.byteLength(lockData,'utf8') <= 65536, '蓝牙钥匙数据不完整')
      const expiresAt = Math.min(end, ticket.expiresAt, issued + lifetime)
      return {alias:ticket.alias, lockId, keyId, mac, start, end, issued, expiresAt, lockData}
    } catch (error) { throw new Problem(safeMessage(error), 'revoked') }
  })
  requireKey(Date.now() >= issued, rollback)
  requireKey(Date.now() < lease.expiresAt, login)
  return lease
}

export async function checkBle(form: Login, signal: AbortSignal): Promise<BleEnrollment> {
  try {
    const ticket = await authenticate(form, signal)
    const lease = await fetchLease(ticket, signal)
    signal.throwIfAborted()
    const enrollment = Object.freeze({lease:Object.freeze(lease), clientId:ticket.clientId,
      accessToken:ticket.accessToken, tokenExpiresAt:ticket.expiresAt})
    checked.add(enrollment)
    return enrollment
  } catch (error) { throw new Problem(signal.aborted ? cancelled : safeMessage(error)) }
}

// Separate key, nonce and associated data from the network vault. All live in the
// same RApp sandbox; neither vault claims hardware-backed protection.
const keyFile = '/data/door-ble-v1.key'
const slot = 'door.ble.sealed.v1'
const clock = 'door.ble.lastSeen.v1'
const aad = new TextEncoder().encode(slot)
let tail = Promise.resolve()
let revision = 0
let blocked = false
function serial<T>(task: () => Promise<T>): Promise<T> {
  const next = tail.then(task)
  tail = next.then(() => {}, () => {})
  return next
}

function info(data: RecordData): BleInfo {
  const {alias, mac, expiresAt, end} = data.lease
  return {binding:data.binding, alias, mac, expiresAt, end}
}

async function erase() {
  let failed = false
  try { await storage.remove(slot) } catch { failed = true }
  try { await files.promises.rm(keyFile, {force:true}) } catch {
    if (failed) {
      try { await storage.set(slot, null) } catch {
        try { await files.promises.writeFileAtomic(keyFile, new Uint8Array(0)) } catch { /* report below */ }
      }
    }
    failed = true
  }
  try { await storage.remove(clock) } catch { failed = true }
  if (failed) throw new Problem('未能完整清除蓝牙钥匙，请重试')
}

export function clearBle(): Promise<void> {
  revision++
  blocked = true
  return serial(erase)
}

async function open(): Promise<RecordData | null> {
  const blob = await storage.get(slot)
  if (blob === null) return null
  requireKey(typeof blob === 'string' && blob.length <= 100000 && /^[a-f0-9]{48}\.[A-Za-z0-9+/]+={0,2}$/.test(blob))
  const key = await files.promises.readFile(keyFile)
  let plain: Uint8Array | undefined
  try {
    requireKey(key.length === 32)
    const cipher = xchacha20poly1305(key, Buffer.from(blob.slice(0,48),'hex'), aad)
    plain = cipher.decrypt(Buffer.from(blob.slice(49),'base64'))
    const text = new TextDecoder('utf-8',{fatal:true}).decode(plain)
    const split = text.indexOf('\n')
    requireKey(split > 0)
    const data: RecordData = JSON.parse(text.slice(0,split))
    data.lease.lockData = text.slice(split + 1)
    return data
  } finally { key.fill(0); plain?.fill(0) }
}

// Keep the raw UTF-8 tail outside the JSON header so even a 64 KiB lease fits
// the 128 KiB storage group after authenticated encryption and Base64 encoding.
async function seal(data: RecordData, version: number) {
  let key: Uint8Array | undefined
  let plain: Uint8Array | undefined
  blocked = true
  try {
    const {lockData,...lease} = data.lease
    const header = JSON.stringify({...data,lease})
    plain = new TextEncoder().encode(header + '\n' + lockData)
    key = crypto.randomBytes(32)
    const nonce = crypto.randomBytes(24)
    const box = xchacha20poly1305(key,nonce,aad).encrypt(plain)
    const blob = nonce.toString('hex') + '.' + Buffer.from(box).toString('base64')
    await storage.remove(slot)
    await files.promises.writeFileAtomic(keyFile,key)
    await storage.set(clock,Date.now())
    await storage.set(slot,blob)
    const verified = await open()
    if (version !== revision || verified?.binding !== data.binding || Date.now() < lease.issued ||
      Date.now() >= lease.expiresAt) throw new Problem(storageError)
    blocked = false
  } catch {
    await erase().catch(() => {})
    throw new Problem(storageError)
  } finally { key?.fill(0); plain?.fill(0) }
}

export async function saveBle(enrollment: BleEnrollment): Promise<BleInfo> {
  if (!checked.delete(enrollment) || Date.now() < enrollment.lease.issued ||
    Date.now() >= enrollment.lease.expiresAt) throw new Problem(login)
  const version = ++revision
  blocked = true
  return serial(async () => {
    if (version !== revision) throw new Problem(cancelled)
    try {
      const data = {...enrollment,binding:crypto.randomBytes(24).toString('hex')}
      await seal(data,version)
      return info(data)
    } catch {
      await erase().catch(() => {})
      throw new Problem(storageError)
    }
  })
}

function validTime(data: RecordData, since: number) {
  const now = Date.now()
  requireKey(now >= since && since >= data.lease.issued, rollback)
  requireKey(now < data.tokenExpiresAt && now < data.lease.end, login)
}

// An expired 24 h cache may be renewed while both underlying grants remain valid.
async function load(version: number): Promise<RecordData | null> {
  if (blocked || version !== revision) return null
  try {
    const data = await open()
    if (!data) return null
    const seen = await storage.get(clock)
    requireKey(typeof seen === 'number' && Number.isSafeInteger(seen), rollback)
    validTime(data, seen)
    if (Date.now() > seen) await storage.set(clock,Date.now())
    return version === revision ? data : null
  } catch (error) {
    if (error instanceof Problem && error.kind === 'revoked' && version === revision) {
      blocked = true
      await erase().catch(() => {})
    }
    throw new Problem(error instanceof Problem ? error.message : login)
  }
}

export function readBle(): Promise<BleInfo | null> {
  const version = revision
  return serial(async () => {
    const data = await load(version).catch(() => null)
    return data ? info(data) : null
  })
}

// The caller's deadline covers the entire operation. When an offline lease is
// available, bound a stalled refresh separately. A user cancellation never falls back.
async function refreshLease(ticket: Ticket, lease: BleLease, signal: AbortSignal, force: boolean) {
  if (force || Date.now() >= lease.expiresAt) return fetchLease(ticket,signal,lease)
  const attempt = new AbortController()
  const abort = () => attempt.abort()
  signal.addEventListener('abort', abort)
  const timer = setTimeout(abort, 4000)
  try {
    return await fetchLease(ticket,attempt.signal,lease)
  } catch (error) {
    if (attempt.signal.aborted && !signal.aborted && !(error instanceof Problem && error.kind === 'revoked'))
      throw new Problem('蓝牙钥匙更新超时', 'temporary')
    throw error
  } finally {
    clearTimeout(timer)
    signal.removeEventListener('abort',abort)
  }
}

let refreshing = -1
export async function resolveBle(binding: string, signal: AbortSignal, force = false): Promise<BleLease> {
  const version = revision
  const since = Date.now()
  if (signal.aborted || refreshing === version) throw new Problem(cancelled)
  refreshing = version
  try {
    const data = await serial(() => load(version))
    if (!data || binding !== data.binding) throw new Problem(login)
    const lease = data.lease
    validTime(data,since)
    if (signal.aborted || version !== revision) throw new Problem(cancelled)
    if (!force && since - lease.issued < refresh && Date.now() < lease.expiresAt) return lease
    const ticket = {alias:lease.alias, clientId:data.clientId, accessToken:data.accessToken,
      expiresAt:data.tokenExpiresAt}
    let next: BleLease
    try {
      next = await refreshLease(ticket,lease,signal,force)
    } catch (error) {
      if (error instanceof Problem && error.kind === 'revoked' && version === revision) {
        await clearBle()
        throw error
      }
      if (signal.aborted || version !== revision) throw new Problem(cancelled)
      if (!(error instanceof Problem) || error.kind !== 'temporary') throw new Problem(safeMessage(error))
      validTime(data,since)
      if (Date.now() >= lease.expiresAt) throw new Problem(expired)
      if (force) throw error
      return lease
    }
    await serial(async () => {
      validTime(data,since)
      if (signal.aborted || version !== revision) throw new Problem(cancelled)
      await seal({...data,lease:next},version)
    })
    if (signal.aborted || version !== revision) throw new Problem(cancelled)
    return next
  } finally {
    if (refreshing === version) refreshing = -1
  }
}
