import { crypto, TcpSocket, TextEncoder, type Timeout } from 'rapp'

const limit = 5000
const timeoutMessage = '往返超时，请检查手机服务'
type Result = { id: string, ok: boolean, message: string, ms: number }

function failure(error: unknown): string {
  const code = typeof error === 'object' && error && 'code' in error ? String(error.code) : String(error)
  if (/PERMISSION|DENIED|EACCES|FORBIDDEN|POLICY/.test(code)) return '宿主拒绝本机连接'
  if (/UNSUPPORTED|METHOD_NOT_FOUND/.test(code)) return '当前版本不支持连接'
  if (/TIMEOUT|ETIMEDOUT/.test(code)) return timeoutMessage
  if (/REFUSED|NETWORK_ERROR/.test(code)) return '连接失败，请检查手机服务'
  return '通信中断，请重试'
}

async function close(socket: TcpSocket) {
  try { await socket.close() } catch { /* The host can close first. */ }
}

export function ping(source: 'g' | 'v' | 'p', done: (result: Result) => void): () => void {
  const start = Date.now()
  let socket: TcpSocket | undefined
  let id = ''
  let stopped = false
  let timer: Timeout | undefined
  const off: Array<() => void> = []

  function cancel() {
    if (stopped) return
    stopped = true
    if (timer !== undefined) clearTimeout(timer)
    for (const unsub of off.splice(0)) unsub()
    if (socket) void close(socket)
  }

  function finish(ok: boolean, message: string) {
    if (stopped) return
    const ms = Date.now() - start
    cancel()
    // A suspended host can deliver data before a delayed timeout callback.
    if (ms < 0 || ms >= limit) done({id, ok: false, message: timeoutMessage, ms: Math.max(0, ms)})
    else done({id, ok, message, ms})
  }

  async function exchange() {
    if (stopped) return
    try {
      id = source + crypto.randomUUID().replace(/-/g, '').toLowerCase().slice(0, 19)
      const expected = 'PONG ' + id + '\n'
      let offset = 0
      let sent = false
      const client = new TcpSocket()
      socket = client
      off.push(client.onError(error => finish(false, failure(error))))
      off.push(client.onClose(event => finish(false, failure(event.errorCode ?? event.reason))))
      off.push(client.onData(bytes => {
        if (stopped) return
        // Compare the one ASCII frame in place. No unbounded buffering of peer data.
        if (!sent || offset + bytes.length > expected.length) return finish(false, '手机回执格式错误')
        for (const byte of bytes) {
          if (byte !== expected.charCodeAt(offset++)) return finish(false, '手机回执不匹配')
        }
        if (offset === expected.length) finish(true, '手机往返成功')
      }))
      await client.connect({host: '127.0.0.1', port: 38761, tls: false, connectTimeoutMs: limit})
      if (stopped) {
        if (client.state === 'open') void close(client)
        return
      }
      const elapsed = Date.now() - start
      if (elapsed < 0 || elapsed >= limit) return finish(false, timeoutMessage)
      sent = true
      await client.send(new TextEncoder().encode('PING ' + id + '\n'))
    } catch (error) {
      finish(false, failure(error))
    }
  }

  timer = setTimeout(() => finish(false, timeoutMessage), limit)
  void Promise.resolve().then(exchange)
  return cancel
}
