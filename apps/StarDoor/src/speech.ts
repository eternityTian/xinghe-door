import { speechRecognition as asr, type SpeechState, type Timeout } from 'rapp'

const noMic = '请检查眼镜连接和麦克风'
const noService = '请检查手机语音服务设置'

export function validPhrase(value: unknown): value is string {
  return typeof value === 'string' && /^[\p{Unified_Ideograph}A-Za-z0-9]{2,12}$/u.test(value)
    && !/^[0-9]+$/.test(value)
}

function hint(error: unknown): string {
  let code = String(error)
  if (error && typeof error === 'object') {
    if ('code' in error) code += ' ' + String(error.code)
    if ('data' in error && error.data && typeof error.data === 'object' && 'code' in error.data)
      code += ' ' + String(error.data.code)
  }
  if (/PERMISSION|DENIED|UNAUTHORIZED/.test(code)) return '请在手机上允许麦克风权限'
  if (/SOURCE_UNAVAILABLE|DISCONNECTED|NO_DEVICE/.test(code)) return noMic
  if (/UNCONFIGURED|UNSUPPORTED|NOT_SUPPORTED/.test(code)) return noService
  if (/ASR_NO_SPEECH/.test(code)) return '没听清，请重试'
  if (/BUSY/.test(code)) return '麦克风忙，请稍后重试'
  if (/NETWORK/.test(code)) return '请检查手机网络'
  if (/CANCEL|BACKGROUND|FOREGROUND/.test(code)) return '识别已中断，请重试'
  return '语音识别失败，请重试'
}

async function discard(id: string) {
  try { await asr.cancel(id) } catch { /* The host may have already ended it. */ }
}

// Only a completed session's whole transcript counts. Never forward or retain the text.
export function listen(
  update: (status: string) => void,
  done: (matched: boolean, message: string) => void,
  allowed: () => boolean,
  phrase: string = '开锁',
): () => void {
  let id = ''
  let closed = false
  let recording = false
  let finishing = false
  let since = Date.now()
  let limit = 5000
  let duration = 15000
  let timer: Timeout | undefined
  const off: Array<() => void> = []
  type Notice = { id: string, at: number, source?: string, state?: SpeechState, error?: string }
  const pending: Notice[] = []

  function close(cancel: boolean) {
    closed = true
    if (timer !== undefined) clearTimeout(timer)
    pending.length = 0
    for (const unsubscribe of off.splice(0)) unsubscribe()
    if (cancel && id) void discard(id)
  }

  function fail(message: string) {
    if (closed) return
    close(true)
    done(false, message)
  }

  function timeout() { fail(recording ? '收音已超时，未发送' : '启动超时，请检查授权') }

  function active() {
    if (closed) return false
    const elapsed = Date.now() - since
    if (elapsed < 0 || elapsed >= limit) timeout()
    else if (!allowed()) fail('请保持眼镜页面可见')
    return !closed
  }

  function arm(ms: number, action: () => void) {
    if (timer !== undefined) clearTimeout(timer)
    if (!closed) timer = setTimeout(() => { if (!closed) action() }, ms)
  }

  function countdown(budget: number) {
    if (!active()) return
    const left = Math.min(budget, since + limit - Date.now())
    if (left <= 0) return timeout()
    const next = (Math.ceil(left / 1000) - 1) * 1000
    if (!finishing) update('正在听  ·  ' + Math.ceil(left / 1000) + ' 秒')
    arm(left - next, () => countdown(next))
  }

  async function finish() {
    if (!active() || finishing) return
    finishing = true
    update('正在核对口令')
    try {
      const final = await asr.finish(id)
      if (!active()) return
      if (final.sessionId !== id || final.source !== 'glasses' || final.state !== 'completed')
        return fail('结果无效，未发送')
      const matched = typeof final.text === 'string' && final.text.trim().replace(/[。.]$/, '') === phrase
      close(false)
      done(matched, matched ? '口令已识别' : '请完整说出已设置的口令')
    } catch (error) { fail(hint(error)) }
  }

  function notice(event: Notice) {
    if (closed) return
    if (!id) {
      if (pending.length >= 32) return fail('语音状态异常')
      pending.push(event)
      return
    }
    if (id !== event.id || !active()) return
    if (event.error !== undefined) return fail(hint(event.error))
    if (event.source !== 'glasses') return fail(noMic)
    if (event.state === 'cancelled' || event.state === 'idle') return fail('收音已中断，未发送')
    if (event.state === 'recording' && !recording) {
      recording = true
      since = event.at
      limit = duration
      countdown(limit)
    } else if (event.state === 'completed') {
      if (!recording) return fail('未确认眼镜收音，未发送')
      void finish()
    }
  }

  async function begin() {
    if (!active()) return
    if (!validPhrase(phrase)) return fail('口令配置无效，请在手机上重新设置')
    try {
      update('正在检查眼镜麦克风')
      arm(limit, timeout)
      const caps = await asr.capabilities()
      if (!active()) return
      if (!caps.available) return fail(noService)
      if (!caps.sources.includes('glasses')) return fail(noMic)
      if (caps.maxDurationMs > 0) duration = Math.min(duration, caps.maxDurationMs)
      update('首次请在手机允许麦克风')
      since = Date.now()
      limit = 15000
      arm(limit, timeout)
      off.push(asr.onState(e => notice({id:e.sessionId, source:e.source, state:e.state, at:Date.now()})))
      off.push(asr.onError(e => notice({id:e.sessionId, error:e.code, at:Date.now()})))
      if (!active()) return
      const started = await asr.start({source:'glasses', language:'zh-CN'})
      if (!active()) return void discard(started.sessionId)
      id = started.sessionId
      if (!id || started.source !== 'glasses') return fail(noMic)
      for (const event of pending.splice(0)) notice(event)
      notice({id, source:started.source, state:started.state, at:Date.now()})
    } catch (error) { fail(hint(error)) }
  }

  void Promise.resolve().then(begin)
  return () => { if (!closed) close(true) }
}
