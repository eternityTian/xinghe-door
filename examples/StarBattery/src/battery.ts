import { crypto, storage, TcpSocket, TextEncoder, type Timeout } from 'rapp'

const key = 'battery.paired.v1'
const hex64 = /^[0-9a-f]{64}$/
const invalid = '手机回执验证失败，请重新配对'
const notPaired = '请先在手机上配对'
const denied = '请检查配对码或重新生成'
const offline = '请在星河助手开启待命'
const failures: Record<string, string> = {
  '-1': '手机离线，请检查待命状态',
  '-2': '未获授权，请在手机上确认',
  '-3': '蓝牙读取失败，请靠近门锁',
  '-4': '手机读取超时，请再试一次',
  '-5': '手机正忙，请稍后重试',
  '-6': '请先解锁手机',
  '-7': '请在星河助手重新导入钥匙',
  '-8': '暂无电量广播，请靠近门锁',
}

async function savedSecret(): Promise<string> {
  const value = await storage.get(key)
  if (value === null) return ''
  if (typeof value !== 'string' || !hex64.test(value)) throw new Error('配对记录无效')
  return value
}

export async function isPaired() { return Boolean(await savedSecret()) }
export async function forget() { await storage.remove(key) }

function mac(secret: string, text: string) {
  // HMAC keys and messages use ASCII text, including the 64 hex digits of K.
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
  try { await socket.close() } catch { /* The host may already have closed. */ }
}

export type Reading = { percent: number, broadcast: boolean }
type Reply = (ok: boolean, message: string, result?: Reading) => void

// Each transaction has one nonce pair, one authenticated reply and no retries.
function exchange(pin: string | null, done: Reply): () => void {
  const pairing = pin !== null
  let stage: 'connecting' | 'challenge' | 'proof' | 'result' = 'connecting'
  let secret = ''
  let nonces = ''
  let line = ''
  let stopped = false
  let socket: TcpSocket | undefined
  let since = Date.now()
  let timer: Timeout
  const off: Array<() => void> = []

  function cancel() {
    if (stopped) return
    stopped = true
    clearTimeout(timer)
    for (const unsubscribe of off.splice(0)) unsubscribe()
    if (socket) void close(socket)
    pin = null
    secret = nonces = line = ''
  }

  function complete(ok: boolean, message: string, result?: Reading) {
    if (stopped) return
    cancel()
    done(ok, message, result)
  }

  function timeout() {
    complete(false, stage === 'result' ? '等待电量回执超时' : pairing ? '配对超时，请生成新码' : '连接手机超时')
  }

  function active() {
    if (stopped) return false
    const elapsed = Date.now() - since
    if (elapsed < 0 || elapsed >= (stage === 'result' ? 30000 : 5000)) timeout()
    return !stopped
  }

  function disconnected() {
    if (!active()) return
    complete(false, pairing ? (stage === 'connecting' ? '请先在星河配对生成配对码' : denied) :
      (stage === 'connecting' ? offline : '手机连接已断开，请检查配对'))
  }

  async function send(text: string) {
    if (!active() || !socket) return
    try { await socket.send(new TextEncoder().encode(text + '\n')) }
    catch { disconnected() }
  }

  // Commit only after authenticating the peer. Closing the transport before
  // awaiting storage prevents a close event from turning success into failure.
  async function commit(value: string) {
    cancel()
    try { await storage.set(key, value) }
    catch { return done(false, '保存失败，请重新配对') }
    done(true, '请在星河助手开启待命')
  }

  function receive(frame: string) {
    if (frame === 'DENIED') return complete(false, pairing ? denied : '配对未通过，请重新配对')
    if (stage === 'challenge') {
      const challenge = /^CHALLENGE ([0-9a-f]{32})$/.exec(frame)
      if (!challenge) return complete(false, invalid)
      nonces += ' ' + challenge[1]
      if (pin !== null) {
        secret = mac(pin, 'PAIR ' + nonces)
        pin = null
        stage = 'proof'
        void send('PROVE ' + mac(secret, 'PROVE ' + nonces))
      } else {
        const signature = mac(secret, 'READ ' + nonces)
        if (!active()) return
        stage = 'result'
        clearTimeout(timer)
        since = Date.now()
        timer = setTimeout(timeout, 30000)
        void send('READ ' + signature)
      }
      return
    }
    if (stage === 'proof') {
      const reply = /^PAIRED ([0-9a-f]{64})$/.exec(frame)
      if (!reply || !equalTag(mac(secret, 'PAIRED ' + nonces), reply[1]))
        return complete(false, invalid)
      if (active()) void commit(secret)
      return
    }
    const match = /^RESULT (0|[1-9][0-9]?|100|10(?:0[1-9]|[1-9][0-9])|1100|-[1-8]) ([0-9a-f]{64})$/.exec(frame)
    if (stage !== 'result' || !match || !equalTag(mac(secret, 'RESULT ' + nonces + ' ' + match[1]), match[2]))
      return complete(false, invalid)
    if (!active()) return
    const code = Number(match[1])
    if (code < 0) return complete(false, failures[match[1]])
    const broadcast = code > 1000
    complete(true, broadcast ? '广播参考' : '蓝牙实测', {percent:broadcast ? code - 1000 : code, broadcast})
  }

  function onData(bytes: Uint8Array) {
    if (!active()) return
    // Max line is RESULT 1100 <64 lowercase hex digits> LF.
    if (stage === 'connecting' || line.length + bytes.length > 77) return complete(false, invalid)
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
      if (pin !== null) {
        if (!/^[0-9]{12}$/.test(pin)) return complete(false, '请输入 12 位数字配对码')
      } else {
        const value = await savedSecret()
        if (!active()) return
        if (!value) return complete(false, notPaired)
        secret = value
      }
      nonces = crypto.randomBytes(16).toString('hex')
      if (!/^[0-9a-f]{32}$/.test(nonces)) return complete(false, '无法生成会话编号')
      const client = new TcpSocket()
      socket = client
      off.push(client.onError(disconnected))
      off.push(client.onClose(disconnected))
      off.push(client.onData(onData))
      await client.connect({host:'127.0.0.1', port:pairing ? 38771 : 38772, tls:false, connectTimeoutMs:5000})
      if (!active()) {
        if (client.state === 'open') void close(client)
        return
      }
      stage = 'challenge'
      await send((pairing ? 'PAIR ' : 'HELLO ') + nonces)
    } catch {
      if (socket) disconnected()
      else if (active()) complete(false, '请检查本机配对记录')
    }
  }

  timer = setTimeout(() => { if (stage !== 'result') timeout() }, 5000)
  void Promise.resolve().then(begin)
  return cancel
}

export function pair(pin: string, done: (ok: boolean, message: string) => void) {
  exchange(pin, (ok, message) => done(ok, message))
}

export function query(done: (reading: Reading | null, message: string) => void) {
  return exchange(null, (_ok, message, reading) => done(reading ?? null, message))
}
