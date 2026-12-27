import { crypto, storage, TcpSocket, TextEncoder, type Timeout } from 'rapp'

const key = 'link.battery.pair.v1'
const hex64 = /^[0-9a-f]{64}$/
const invalid = '手机回执未通过验证'
const connection = '手机请先点等待眼镜查询'
const pairConnection = '请先在星河接收开启配对'
const failures: Record<string, string> = {
  '-1': '蓝牙读取失败，请靠近门锁',
  '-2': '手机读取超时',
  '-3': '手机已取消查询',
  '-4': '测试钥匙已过期',
  '-5': '请检查手机蓝牙和权限',
}

async function savedSecret(): Promise<string> {
  const value = await storage.get(key)
  if (value === null) return ''
  if (typeof value !== 'string' || !hex64.test(value)) throw new Error('配对记录无效')
  return value
}

// Only explicit pairing can create a key. Concurrent retries share a single write.
let creating: Promise<string> | undefined
async function pairingSecret(): Promise<string> {
  if (creating) return creating
  creating = (async () => {
    const existing = await savedSecret()
    if (existing) return existing
    const value = crypto.randomBytes(32).toString('hex')
    if (!hex64.test(value)) throw new Error('配对值无效')
    await storage.set(key, value)
    return value
  })()
  try { return await creating } finally { creating = undefined }
}

function shortHash(secret: string): string {
  return crypto.createHash('sha256').update(secret).digest('hex').slice(0, 8).toUpperCase()
}

export async function fingerprint(): Promise<string> {
  try {
    const secret = await savedSecret()
    return secret ? shortHash(secret) : ''
  } catch { return '' }
}

function mac(secret: string, text: string): string {
  // Both peers use the ASCII hex string as the HMAC key, not decoded bytes.
  return crypto.createHmac('sha256', secret).update(text).digest('hex')
}

function equalTag(expected: string, actual: string): boolean {
  if (expected.length !== 64 || actual.length !== 64) return false
  let difference = 0
  for (let i = 0; i < 64; i++) difference |= expected.charCodeAt(i) ^ actual.charCodeAt(i)
  return difference === 0
}

async function close(socket: TcpSocket) {
  try { await socket.close() } catch { /* The host may already have closed. */ }
}

type Reply = (ok: boolean, message: string, percent?: number) => void

function exchange(pairing: boolean, done: Reply): () => void {
  let stage: 'connecting' | 'pair' | 'challenge' | 'result' = 'connecting'
  let secret = ''
  let nonces = ''
  let line = ''
  let stopped = false
  let socket: TcpSocket | undefined
  const off: Array<() => void> = []
  let since = Date.now()
  let timer: Timeout

  function cancel() {
    if (stopped) return
    stopped = true
    clearTimeout(timer)
    for (const unsubscribe of off.splice(0)) unsubscribe()
    if (socket) void close(socket)
    secret = nonces = line = ''
  }

  function complete(ok: boolean, message: string, percent?: number) {
    if (stopped) return
    cancel()
    done(ok, message, percent)
  }

  function timeout() {
    complete(false, stage === 'result' ? '等待电量回执超时' : '连接手机超时')
  }

  function active(): boolean {
    if (stopped) return false
    const elapsed = Date.now() - since
    if (elapsed < 0 || elapsed >= (stage === 'result' ? 30000 : 5000)) timeout()
    return !stopped
  }

  function disconnected() {
    if (active()) complete(false, stage === 'result' ? '手机连接已断开' : pairing ? pairConnection : connection)
  }

  async function send(text: string) {
    if (!active() || !socket) return
    try { await socket.send(new TextEncoder().encode(text + '\n')) }
    catch { disconnected() }
  }

  function receive(frame: string) {
    if (frame === 'BUSY') return complete(false, '手机服务忙，请稍后重试')
    if (frame === 'DENIED') return complete(false, '请在手机核对配对和授权')
    if (stage === 'pair') {
      const tag = shortHash(secret)
      if (frame === 'PAIRED ' + tag) return complete(true, '已配对')
      if (frame === 'PENDING ' + tag) return complete(false, '请到星河接收核对并批准')
      return complete(false, invalid)
    }
    if (stage === 'challenge') {
      const challenge = /^CHALLENGE ([0-9a-f]{32})$/.exec(frame)
      if (!challenge) return complete(false, invalid)
      nonces += ' ' + challenge[1]
      const signature = mac(secret, 'READ ' + nonces)
      if (!active()) return
      stage = 'result'
      clearTimeout(timer)
      since = Date.now()
      timer = setTimeout(timeout, 30000)
      void send('READ ' + signature)
      return
    }
    const match = /^RESULT (0|[1-9][0-9]?|100|-[1-5]) ([0-9a-f]{64})$/.exec(frame)
    if (!match || !equalTag(mac(secret, 'RESULT ' + nonces + ' ' + match[1]), match[2]))
      return complete(false, invalid)
    if (!active()) return
    const code = match[1]
    if (code[0] === '-') return complete(false, failures[code])
    complete(true, '门锁电量 ' + code + '%', Number(code))
  }

  function onData(bytes: Uint8Array) {
    if (!active()) return
    // Longest valid reply is "RESULT 100 " + 64 hex characters + LF.
    if (stage === 'connecting' || line.length + bytes.length > 76) return complete(false, invalid)
    for (let i = 0; i < bytes.length; i++) {
      const byte = bytes[i]
      if (byte === 10 && i === bytes.length - 1) {
        const frame = line
        line = ''
        try { receive(frame) } catch { complete(false, invalid) }
        return
      }
      if (byte < 32 || byte > 126) return complete(false, invalid)
      line += String.fromCharCode(byte)
    }
  }

  async function begin() {
    if (!active()) return
    try {
      const value = await (pairing ? pairingSecret() : savedSecret())
      if (!active()) return
      if (!value) return complete(false, '请先在手机完成配对')
      secret = value
      if (!pairing) {
        nonces = crypto.randomBytes(16).toString('hex')
        if (!/^[0-9a-f]{32}$/.test(nonces)) return complete(false, '无法生成查询编号')
      }
      const client = new TcpSocket()
      socket = client
      off.push(client.onError(disconnected))
      off.push(client.onClose(disconnected))
      off.push(client.onData(onData))
      await client.connect({host: '127.0.0.1', port: pairing ? 38761 : 38762, tls: false, connectTimeoutMs: 5000})
      if (!active()) {
        if (client.state === 'open') void close(client)
        return
      }
      stage = pairing ? 'pair' : 'challenge'
      await send(pairing ? 'PAIR ' + secret : 'HELLO ' + nonces)
    } catch {
      if (socket) disconnected()
      else if (active()) complete(false, '请检查本机配对记录')
    }
  }

  timer = setTimeout(() => { if (stage !== 'result') timeout() }, 5000)
  void Promise.resolve().then(begin)
  return cancel
}

export function pair(done: (ok: boolean, message: string) => void): () => void {
  return exchange(true, (ok, message) => done(ok, message))
}

export function query(done: (percent: number | null, message: string) => void): () => void {
  return exchange(false, (_ok, message, percent) => done(percent ?? null, message))
}
