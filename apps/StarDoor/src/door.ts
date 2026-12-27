import { Buffer, crypto, storage, TcpSocket, TextEncoder, type Timeout } from 'rapp'
import { gcm } from '@noble/ciphers/aes.js'
import type { BleLease } from './ble'

const pairKey = 'door.paired.v1'
const lastCommit = 'door.lastCommit.v1'
const hex64 = /^[0-9a-f]{64}$/
const invalid = '回执未通过验证'
const hidden = '请保持眼镜页面可见'
const unavailable = '请在星河助手开启待命或演练'
const autoUnavailable = '请检查星河助手版本和待命状态'
const cooldown = 30_000
const replies: Record<string, string> = {
  '1': '请现场核实门状态',
  '2': '仅演练，未开门',
  '-1': '本次未执行',
  '-2': '请检查星河助手待命状态',
  '-3': '手机蓝牙不可用，未发送',
  '-4': '请现场核查，切勿重复提交',
  '-5': '手机正忙',
  '-6': '本次授权已过期',
  '-7': '手机拒绝本次请求',
}

async function savedSecret(): Promise<string> {
  const value = await storage.get(pairKey)
  if (value === null) return ''
  if (typeof value !== 'string' || !hex64.test(value)) throw new Error('配对记录无效')
  return value
}

export async function isPaired() { return Boolean(await savedSecret()) }
export async function pairBinding() {
  const secret = await savedSecret()
  return secret ? mac(secret, 'XINGHE LOCAL BINDING v1') : ''
}
export async function forget() { await storage.remove(pairKey) }

export async function coolingDown() {
  const last = await storage.get(lastCommit)
  return last !== null && (typeof last !== 'number' || !Number.isSafeInteger(last) ||
    last < 0 || Date.now() - last < cooldown)
}

export async function markCommit() {
  await storage.set(lastCommit, Date.now())
}

function mac(secret: string, text: string) {
  // The derived key is the literal 64-character ASCII hex string on both sides.
  const tag = crypto.createHmac('sha256', secret).update(text).digest('hex')
  if (!hex64.test(tag)) throw new Error('校验失败')
  return tag
}

function equalTag(expected: string, actual: string) {
  if (!hex64.test(actual)) return false
  let difference = 0
  for (let i = 0; i < 64; i++) difference |= expected.charCodeAt(i) ^ actual.charCodeAt(i)
  return difference === 0
}

async function close(socket: TcpSocket) {
  try { await socket.close() } catch { /* May already be closed. */ }
}

type Progress = (state: 'committed', mode: Mode) => void
type Done = (code: number | null, message: string) => void
type Operation = { cancel: () => void }
type Mode = 'TEST' | 'VOICE' | 'AUTO'
type Stage = 'connecting' | 'challenge' | 'proof' | 'offer' | 'reserving' | 'result'
type Payload = Omit<BleLease, 'alias'>
let occupied = false
let spent = false

function valid(lease: Payload) {
  const { lockId, keyId, mac, start, end, issued, expiresAt, lockData } = lease
  const now = Date.now()
  return [lockId, keyId, start, end, issued, expiresAt].every(n => Number.isSafeInteger(n) && n > 0) &&
    lockId <= 2147483647 && keyId <= 2147483647 && start <= issued && issued <= now &&
    now < expiresAt && expiresAt <= end && end <= 253402271999999 && expiresAt - issued <= 86400000 &&
    typeof mac === 'string' && /^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(mac) &&
    mac !== '00:00:00:00:00:00' && mac !== 'FF:FF:FF:FF:FF:FF' &&
    typeof lockData === 'string' && lockData.length <= 65536 && !!lockData.trim() &&
    Buffer.byteLength(lockData, 'utf8') <= 65536
}

function seal(secret: string, context: string, mode: Mode, lease: Payload) {
  const { lockId, keyId, mac, start, end, issued, expiresAt } = lease
  const meta = { lockId, keyId, mac, start, end, issued, expiresAt }
  const data = mode === 'TEST' ? meta : { ...meta, lockData: lease.lockData }
  const encoder = new TextEncoder()
  const iv = crypto.randomBytes(12)
  const key = crypto.createHmac('sha256', secret).update('KEY2 ' + context).digest()
  let plain: Uint8Array | undefined
  try {
    if (key.length !== 32 || iv.length !== 12) throw new Error()
    plain = encoder.encode(JSON.stringify(data))
    if (plain.length > (mode === 'TEST' ? 512 : 6 * 65536 + 512)) throw new Error()
    const encrypted = gcm(key, iv, encoder.encode('COMMIT2 ' + context)).encrypt(plain)
    const prefix = iv.toString('hex') + ' '
    return {
      line: 'COMMIT2 ' + prefix + Buffer.from(encrypted).toString('base64'),
      receipt: context + ' ' + prefix + Buffer.from(encrypted.subarray(-16)).toString('hex'),
    }
  } finally {
    key.fill(0)
    plain?.fill(0)
  }
}

function exchange(pin: string | null, allowed: () => boolean, progress: Progress, done: Done,
  issuedAt = Date.now(), automatic = false, lease?: Payload, expectedPair?: string): Operation {
  const pairing = pin !== null
  const waiting = automatic ? autoUnavailable : unavailable
  let stage: Stage = 'connecting'
  let mode: Mode | undefined
  let secret = ''
  let context = ''
  let line = ''
  let stopped = false
  let socket: TcpSocket | undefined
  let since = issuedAt
  let limit = pairing ? 5000 : 4000
  let timer: Timeout | undefined
  let epoch = 0
  const off: Array<() => void> = []

  if (occupied || (!pairing && spent)) {
    const message = occupied ? '本次请求正在处理' : '本轮已提交，请勿重复'
    void Promise.resolve().then(() => { if (!stopped) done(null, message) })
    return {cancel:() => { stopped = true }}
  }
  occupied = true

  function detach() {
    stopped = true
    if (timer !== undefined) clearTimeout(timer)
    for (const unsubscribe of off.splice(0)) unsubscribe()
    if (socket) void close(socket)
    pin = null
    lease = undefined
    secret = context = line = ''
  }

  function cancel() {
    if (stopped) return
    detach()
    occupied = false
  }

  function complete(code: number | null, message: string) {
    if (stopped) return
    cancel()
    done(code, message)
  }

  // After a write was attempted, transport failure cannot prove non-execution.
  function fail(message: string) {
    if (stage === 'result') complete(-4, replies['-4'])
    else complete(null, message)
  }

  function arm() {
    if (timer !== undefined) clearTimeout(timer)
    const token = ++epoch
    timer = setTimeout(() => {
      if (!stopped && token === epoch) fail(pairing ? '配对超时，请生成新码' : '本次请求超时')
    }, limit)
  }

  function active() {
    if (stopped) return false
    const elapsed = Date.now() - since
    if (!Number.isSafeInteger(elapsed) || elapsed < 0 || elapsed >= limit)
      fail(pairing ? '配对超时，请生成新码' : '本次请求超时')
    else {
      try { if (!allowed()) fail(hidden) } catch { fail(hidden) }
    }
    return !stopped
  }

  function disconnected() {
    if (!active()) return
    fail(pairing ? (stage === 'connecting' ? '请先在星河助手生成开门配对码' : '请核对配对码或生成新码') :
      (stage === 'connecting' || (automatic && stage === 'offer') ? waiting : '连接中断，本次未提交'))
  }

  async function send(text: string) {
    try {
      const bytes = new TextEncoder().encode(text + '\n')
      for (let i = 0; i < bytes.length; i += 16384) {
        if (!active() || !socket) return
        await socket.send(bytes.subarray(i, i + 16384))
      }
    } catch { disconnected() }
  }

  async function savePairing(value: string) {
    detach()
    let ok = false
    try { await storage.set(pairKey, value); ok = true }
    catch { /* Display no storage or protocol details. */ }
    occupied = false
    done(ok ? 0 : null, ok ? '首次使用请先在星河助手中演练' : '保存失败，请重新配对')
  }

  async function commit() {
    if (!active() || !mode || stage !== 'offer') return
    stage = 'reserving'
    try {
      // Make re-entry fail closed, including a restart between send and DONE.
      const current = await savedSecret()
      if (!active()) return
      if (!current || !equalTag(secret, current)) return fail('请检查开门配对')
      if (spent || await coolingDown()) return fail('操作过快，请核实门状态')
      if (!active()) return
      if (!lease || !valid(lease)) return fail('请重新验证蓝牙钥匙')
      const proof = seal(secret, context, mode, lease)
      if (!active()) return
      // A signed TEST offer can only receive metadata. Keep the single-use
      // guard for this launch without starting a physical unlock cooldown.
      if (mode !== 'TEST') await markCommit()
      if (!active()) return
      if (!equalTag(secret, await savedSecret()) || !active()) return fail('请检查开门配对')
      if (!lease || !valid(lease)) return fail('请重新验证蓝牙钥匙')
      if (!socket || spent) return fail('本轮已结束')
      context = proof.receipt
      lease = undefined
      spent = true
      stage = 'result'
      since = Date.now()
      limit = 30000
      arm()
      progress('committed', mode)
      await send(proof.line)
    } catch { fail('本机记录异常，已停止') }
  }

  function receive(frame: string) {
    if (frame === 'DENIED') return fail(pairing ? '请核对配对码或生成新码' : waiting)
    if (stage === 'challenge' && pin !== null) {
      const challenge = /^CHALLENGE ([0-9a-f]{32})$/.exec(frame)
      if (!challenge) return fail(invalid)
      context += ' ' + challenge[1]
      secret = mac(pin, 'LINK ' + context)
      pin = null
      stage = 'proof'
      void send('PROVE ' + mac(secret, 'PROVE ' + context))
      return
    }
    if (stage === 'proof') {
      const reply = /^PAIRED ([0-9a-f]{64})$/.exec(frame)
      if (!reply || !equalTag(mac(secret, 'PAIRED ' + context), reply[1])) return fail(invalid)
      if (active()) void savePairing(secret)
      return
    }
    if (stage === 'offer') {
      const reply = /^OFFER2 ([0-9a-f]{32}) (TEST|VOICE|AUTO) ([0-9a-f]{32}) ([0-9a-f]{64})$/.exec(frame)
      if (!reply || (reply[2] !== 'TEST' && reply[2] !== (automatic ? 'AUTO' : 'VOICE'))) return fail(invalid)
      context += ' ' + reply[1] + ' ' + reply[2] + ' ' + reply[3]
      if (!equalTag(mac(secret, 'OFFER2 ' + context), reply[4])) return fail(invalid)
      if (!active()) return
      mode = reply[2] as Mode
      void commit()
      return
    }
    const match = /^DONE2 (1|2|-[1-7]) ([0-9a-f]{64})$/.exec(frame)
    if (stage !== 'result' || !match || !equalTag(mac(secret, 'DONE2 ' + context + ' ' + match[1]), match[2]))
      return fail(invalid)
    if ((match[1] === '1' && mode === 'TEST') || (match[1] === '2' && mode !== 'TEST'))
      return fail(invalid)
    if (active()) complete(Number(match[1]), replies[match[1]])
  }

  function onData(bytes: Uint8Array) {
    if (!active()) return
    // Exactly one ASCII LF line per turn. The longest valid OFFER2 is 144 bytes.
    if (stage === 'connecting' || stage === 'reserving' ||
        line.length + bytes.length > 144) return fail(invalid)
    for (let i = 0; i < bytes.length; i++) {
      const byte = bytes[i]
      if (byte === 10 && i === bytes.length - 1) {
        const frame = line
        line = ''
        try { receive(frame) } catch { fail(invalid) }
        return
      }
      if (byte < 32 || byte > 126) return fail(invalid)
      line += String.fromCharCode(byte)
    }
  }

  async function begin() {
    if (!active()) return
    try {
      if (pin !== null) {
        if (!/^[0-9]{12}$/.test(pin)) return fail('请输入 12 位数字配对码')
      } else {
        const value = await savedSecret()
        if (!active()) return
        if (!value || !expectedPair || !equalTag(mac(value, 'XINGHE LOCAL BINDING v1'), expectedPair))
          return fail('请先完成开门配对')
        if (!lease || !valid(lease)) return fail('请重新验证蓝牙钥匙')
        if (await coolingDown()) return fail('操作过快，请核实门状态')
        if (!active()) return
        secret = value
      }
      const nonce = crypto.randomBytes(16).toString('hex')
      if (!/^[0-9a-f]{32}$/.test(nonce)) return fail('无法生成会话编号')
      context = pairing ? nonce : (automatic ? 'BLE2 AUTO ' : 'BLE2 VOICE ') + nonce
      const client = new TcpSocket()
      socket = client
      off.push(client.onError(disconnected))
      off.push(client.onClose(disconnected))
      off.push(client.onData(onData))
      await client.connect({host:'127.0.0.1', port:pairing ? 38781 : 38782, tls:false, connectTimeoutMs:limit})
      if (!active()) {
        if (client.state === 'open') void close(client)
        return
      }
      stage = pairing ? 'challenge' : 'offer'
      await send(pairing ? 'LINK ' + nonce : context)
    } catch {
      if (socket) disconnected()
      else if (active()) fail('请检查本机配对记录')
    }
  }

  arm()
  void Promise.resolve().then(begin)
  return {cancel}
}

export function pair(pin: string, done: (ok: boolean, message: string) => void) {
  if (typeof pin !== 'string') return done(false, '请输入 12 位数字配对码')
  exchange(pin, () => true, () => {}, (code, message) => done(code === 0, message))
}

export function request(allowed: () => boolean, progress: Progress, done: Done, issuedAt: number,
  automatic: boolean, lease: BleLease, expectedPair: string): Operation {
  const { lockId, keyId, mac, start, end, issued, expiresAt, lockData } = lease
  return exchange(null, allowed, progress, done, issuedAt, automatic,
    { lockId, keyId, mac, start, end, issued, expiresAt, lockData }, expectedPair)
}
