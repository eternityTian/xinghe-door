import { speechRecognition as asr, type SpeechState, type Timeout } from 'rapp'

const noMic = '请检查眼镜连接和麦克风'
const noService = '请检查手机语音服务设置'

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

// One visible launch or manual retry owns one session. Never retain partial recognition text.
export function listen(
  update: (status: string) => void,
  done: (matched: boolean, message: string) => void,
  phrase: '打卡' | '查询门锁电量' = '打卡',
): () => void {
  let id = ''
  let closed = false
  let phase: 'starting' | 'recording' | 'recognizing' | 'finishing' = 'starting'
  let duration = 15000
  let timer: Timeout | undefined
  const off: Array<() => void> = []
  type Notice = { id: string, at: number, state?: SpeechState, error?: string }
  const pending: Notice[] = []

  function arm(ms: number, action: () => void) {
    if (timer !== undefined) clearTimeout(timer)
    if (!closed) timer = setTimeout(() => { if (!closed) action() }, ms)
  }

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

  function processing() {
    update('正在识别，请稍候')
    arm(15000, () => fail('识别超时，请重试'))
  }

  async function finish() {
    if (closed || phase === 'finishing') return
    phase = 'finishing'
    processing()
    if (closed) return
    try {
      const final = await asr.finish(id)
      if (closed) return
      if (final.sessionId !== id || final.source !== 'glasses' || final.state !== 'completed')
        return fail('结果无效，请重试')
      const matched = final.text?.replace(/[\s，。！？、,.!?“”「」]/g, '') === phrase
      close(false)
      done(matched, matched ? '已识别「' + phrase + '」' : '请只说「' + phrase + '」')
    } catch (error) { fail(hint(error)) }
  }

  function countdown(end: number, budget = duration) {
    // A wall-clock correction must not extend the original recording window.
    const left = Math.min(budget, end - Date.now())
    if (left <= 0) { void finish(); return }
    const seconds = Math.ceil(left / 1000)
    const next = (seconds - 1) * 1000
    update('正在听「' + phrase + '」 · ' + seconds + ' 秒')
    arm(left - next, () => countdown(end, next))
  }

  function notice(event: Notice) {
    if (closed) return
    if (!id) { pending.push(event); return }
    if (event.id !== id) return
    if (event.error !== undefined) return fail(hint(event.error))
    if (event.state === 'cancelled') return fail('识别已中断，请重试')
    if (phase === 'finishing') return
    if (event.state === 'completed') { void finish(); return }
    if (event.state === 'recording' && phase === 'starting') {
      phase = 'recording'
      countdown(event.at + duration)
    } else if (event.state === 'recognizing' && phase !== 'recognizing') {
      phase = 'recognizing'
      processing()
    }
  }

  async function begin(retry = true) {
    if (closed) return
    try {
      update('正在检查眼镜麦克风')
      arm(8000, () => fail('检查超时，请重试'))
      const caps = await asr.capabilities()
      if (closed) return
      if (retry && caps.available && !caps.sources.includes('glasses')) {
        arm(500, () => { void begin(false) })
        return
      }
      if (!caps.available) return fail(noService)
      if (!caps.sources.includes('glasses')) return fail(noMic)
      if (caps.maxDurationMs > 0) duration = Math.min(duration, caps.maxDurationMs)
      update('正在启动，首次请在手机授权')
      if (closed) return
      arm(45000, () => fail('启动超时，请检查手机授权'))
      // Events can precede the start response. Only replay events for its session ID.
      off.push(asr.onState(e => notice({id:e.sessionId, state:e.state, at:Date.now()})))
      off.push(asr.onError(e => notice({id:e.sessionId, error:e.code, at:Date.now()})))
      const started = await asr.start({source:'glasses', language:'zh-CN'})
      if (closed) return void discard(started.sessionId)
      id = started.sessionId
      if (!id || started.source !== 'glasses') return fail(noMic)
      for (const event of pending.splice(0)) notice(event)
      notice({id, state:started.state, at:Date.now()})
    } catch (error) { fail(hint(error)) }
  }

  void Promise.resolve().then(() => begin())
  return () => { if (!closed) close(true) }
}
