import { appContext, speechRecognition as asr, type SpeechCapabilities, type SpeechSession, type Timeout } from 'rapp'
import { session, type SpeechMode } from './session'

const noService = '语音不可用，请检查手机语音配置'

function updateSources(caps: SpeechCapabilities) {
  const issue = !caps.available ? noService : caps.sources.includes(session.mic) ?
    '' : '语音服务未列出' + session.micName + '麦克风'
  session.setAvailability(issue || session.micName + '语音可用', caps.available ? caps.sources : [])
  return issue
}

function errorHint(error: unknown) {
  let code = String(error)
  if (typeof error === 'object' && error) {
    if ('code' in error) code += ' ' + String(error.code)
    if ('data' in error) code += ' ' + JSON.stringify(error.data)
  }
  if (/PERMISSION|DENIED|UNAUTHORIZED/.test(code)) return '请在手机上允许麦克风权限'
  if (/ASR_UNCONFIGURED/.test(code)) return noService
  if (/SOURCE_UNAVAILABLE|DEVICE_DISCONNECTED|NO_DEVICE/.test(code)) return session.micName + '麦克风不可用，请检查连接'
  if (/ASR_NO_SPEECH/.test(code)) return '没听清，请再说一次「打卡」'
  if (/BACKGROUND|FOREGROUND/.test(code)) return '请将应用切回前台'
  if (/BUSY/.test(code)) return '麦克风正忙，请稍后重试'
  if (/CANCEL/.test(code)) return '识别已取消'
  if (/UNSUPPORTED|NOT_SUPPORTED/.test(code)) return '当前版本不支持语音识别'
  if (/NETWORK/.test(code)) return '语音服务连接失败，请检查网络'
  if (/TIMEOUT/.test(code)) return '识别超时，请重试'
  return '语音识别失败，请重试'
}

function discard(id: string) {
  void asr.cancel(id).catch(() => {})
}

type Notice = SpeechSession | {sessionId: string, code: string}

// B is a manual retry. C is the single opportunity on a fresh launch.
class Attempt {
  private readonly source: 'glasses' | 'phone'
  private id = ''
  private stopped = false
  private finishing = false
  private timer?: Timeout
  private duration: number
  private pending: Array<{ event: Notice, at: number }> = []
  private off: Array<() => void> = []

  constructor(readonly mode: SpeechMode) {
    this.source = mode === 'C' ? 'glasses' : session.mic
    this.duration = mode === 'C' ? 15000 : 5000
  }

  private arm(ms: number, action: () => void) {
    if (this.timer) clearTimeout(this.timer)
    this.timer = setTimeout(() => { if (!this.stopped) action() }, ms)
  }

  private close() {
    this.stopped = true
    if (this.timer) clearTimeout(this.timer)
    for (const unsubscribe of this.off) unsubscribe()
    this.pending = []
    current = undefined
  }

  cancel(message = '已取消') {
    if (this.stopped) return
    this.close()
    if (this.id) discard(this.id)
    session.speech('idle', message, message)
  }

  async start() {
    session.mode = this.mode
    const reason = this.mode === 'C' ? '启动自动收音' : '眼镜按键'
    session.speech('starting', '正在检查' + session.micName + '麦克风', '第 ' + session.round + ' 轮 · ' + reason)
    await this.prepare(true)
  }

  private async prepare(first: boolean) {
    this.arm(8000, () => this.cancel('语音检查超时，请重试'))
    try {
      const caps = await asr.capabilities()
      if (this.stopped) return
      if (this.mode === 'C') {
        if (!appContext.isSceneVisible('glasses')) return this.cancel('眼镜页已隐藏，已取消')
        // Display can be ready just before the glasses mic is published.
        // Retry the capability query once, never retry microphone acquisition.
        if (first && caps.available && !caps.sources.includes('glasses')) {
          this.arm(500, () => { void this.prepare(false) })
          return
        }
      }
      const issue = updateSources(caps)
      if (issue) return this.cancel(issue)
      if (caps.maxDurationMs > 0) this.duration = Math.min(this.duration, caps.maxDurationMs)
      // A first-use permission prompt can take longer than the recording.
      session.speech('starting', '正在启动，首次请在手机授权')
      this.arm(45000, () => this.cancel('启动超时，请检查手机授权'))
      this.off.push(asr.onState(e => this.notice(e)))
      this.off.push(asr.onError(e => this.notice(e)))
      const started = await asr.start({ source: this.source, language: 'zh-CN' })
      if (this.stopped) return discard(started.sessionId)
      this.id = started.sessionId
      if (started.source !== this.source) return this.cancel('麦克风来源不符，已取消')
      // The host may have emitted state or error events before resolving start().
      for (const { event, at } of this.pending) this.notice(event, at)
      this.pending = []
      this.notice(started)
    } catch (error) {
      this.cancel(errorHint(error))
    }
  }

  private notice(event: Notice, at = Date.now()) {
    if (this.stopped) return
    if (!this.id) { this.pending.push({event, at}); return }
    if (event.sessionId !== this.id) return
    if ('code' in event) return this.cancel(errorHint(event))
    if (event.state === 'cancelled') return this.cancel('识别已被中断')
    if (this.finishing) return
    if (event.state === 'completed') { void this.finish(); return }
    if (event.state === 'recording' && session.phase === 'starting') {
      this.listenUntil(at + this.duration, true)
    } else if (event.state === 'recognizing' && session.phase !== 'processing') {
      this.waitForText()
    }
  }

  private listenUntil(end: number, first: boolean) {
    // Base each update on the original deadline, not the number of timer ticks.
    const left = end - Date.now()
    if (left <= 0) { void this.finish(); return }
    const seconds = Math.ceil(left / 1000)
    const countdown = this.mode === 'C' ? '  ·  ' + seconds + ' 秒' : ''
    session.speech('listening', session.micName + '正在听，请说「打卡」' + countdown,
      first ? session.micName + '麦克风已启动' : undefined)
    if (this.mode === 'B' || seconds === 1) this.arm(left, () => { void this.finish() })
    else this.arm(left - (seconds - 1) * 1000, () => this.listenUntil(end, false))
  }

  private waitForText() {
    session.speech('processing', '正在识别，请稍候')
    this.arm(15000, () => this.cancel('识别超时，请重试'))
  }

  async finish() {
    if (this.stopped || !this.id || this.finishing) return
    this.finishing = true
    this.waitForText()
    try {
      const final = await asr.finish(this.id)
      if (this.stopped) return
      if (final.sessionId !== this.id || final.source !== this.source) {
        return this.cancel('识别结果来源不符，请重试')
      }
      if (final.state !== 'completed') return this.cancel('没有取得完整结果，请重试')
      if (!final.text) return this.cancel('没听清，请再说一次「打卡」')
      const words = final.text.replace(/[\s，。！？、,.!?“”「」]/g, '')
      this.close()
      if (words === '打卡') session.speechCheckIn()
      else session.speech('idle', '口令未匹配，请只说「打卡」', '听到其他内容，未打卡')
    } catch (error) {
      this.cancel(errorHint(error))
    }
  }
}

let current: Attempt | undefined
let probe = 0
// A visibility event does not identify its cause. Consume the launch exactly
// once, including on manual interaction, timeout, disconnection or failure.
let launchUntil = Date.now() + 10000

export function glassesVisibility(visible: boolean) {
  if (!visible) {
    if (current?.mode === 'C') current.cancel('眼镜页已隐藏，已取消')
    return
  }
  const eligible = Date.now() < launchUntil
  launchUntil = 0
  if (eligible && !current && session.mic === 'glasses') begin('C')
  else void checkSpeech()
}

export async function checkSpeech() {
  if (current) return
  const ticket = ++probe
  try {
    const caps = await asr.capabilities()
    if (ticket === probe) updateSources(caps)
  } catch {
    if (ticket === probe) session.setAvailability('未能检查语音，请按键重试')
  }
}

// Only an explicit phone-side choice changes the source, never a failed start.
export function switchSource() {
  if (current) return
  launchUntil = 0
  if (session.mic === 'phone' || session.hasPhoneMic) {
    session.mic = session.mic === 'phone' ? 'glasses' : 'phone'
    session.setAvailability('正在检查语音来源')
    session.nextRound('手机')
  }
  void checkSpeech()
}

export function pressSpeech() {
  if (current) {
    if (session.phase === 'listening') void current.finish()
    return
  }
  begin('B')
}

function begin(mode: SpeechMode) {
  launchUntil = 0
  probe++
  current = new Attempt(mode)
  void current.start()
}

export function cancelOrNext(side: '眼镜' | '手机') {
  launchUntil = 0
  if (current) current.cancel()
  else session.nextRound(side)
}

export function stopSpeech() {
  launchUntil = 0
  probe++
  current?.cancel('眼镜页面关闭，已取消')
}
