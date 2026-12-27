import { storage } from 'rapp'

const key = 'voicetest.history.v1'
const maxEvents = 12
export type SpeechPhase = 'idle' | 'starting' | 'listening' | 'processing'
export type SpeechMode = 'B' | 'C'

function clock() {
  const d = new Date()
  return [d.getHours(), d.getMinutes(), d.getSeconds()].map(n => String(n).padStart(2, '0')).join(':')
}

class TestSession {
  launch = 0
  round = 1
  count = 0
  last = ''
  registration = '注册中'
  bCount = 0
  cCount = 0
  mode: SpeechMode = 'C'
  phase: SpeechPhase = 'idle'
  speechStatus = ''
  availability = '正在检查眼镜语音'
  mic: 'glasses' | 'phone' = 'glasses'
  hasPhoneMic = false
  sources = '检查中'
  glassesVisible?: boolean
  history: string[] = []
  private persistent = true
  private saving = Promise.resolve()
  private listeners = new Set<() => void>()

  async start() {
    try {
      const saved = await storage.get(key)
      if (saved && typeof saved === 'object' && !Array.isArray(saved)) {
        if (typeof saved.launch === 'number' && Number.isSafeInteger(saved.launch) && saved.launch > 0)
          this.launch = saved.launch
        if (Array.isArray(saved.history))
          this.history = saved.history.filter((x): x is string => typeof x === 'string').slice(0, maxEvents)
      }
    } catch {
      this.persistent = false
    }
    this.launch++
    this.record('应用启动  #' + this.launch)
  }

  get persistenceLabel() {
    return this.persistent ? '最近记录 · 仅存本机' : '存储不可用 · 仅本次'
  }

  subscribe(refresh: () => void) {
    this.listeners.add(refresh)
    refresh()
    return () => { this.listeners.delete(refresh) }
  }

  register(ok: boolean) {
    this.registration = ok ? '已注册' : '注册失败'
    this.record('测试工具' + this.registration)
  }

  private refresh() {
    for (const refresh of this.listeners) refresh()
  }

  get micName() {
    return this.mic === 'glasses' ? '眼镜' : '手机'
  }

  setAvailability(message: string, sources: readonly string[] = []) {
    if (this.speechStatus === this.availability) this.speechStatus = ''
    this.availability = message
    this.hasPhoneMic = sources.includes('phone')
    this.sources = sources.map(s => s === 'glasses' ? '眼镜' : '手机').join(' / ') || '未检出'
    this.refresh()
  }

  speech(phase: SpeechPhase, status: string, event?: string) {
    this.phase = phase
    this.speechStatus = status
    if (event) this.record(this.mode + ' · ' + event)
    else this.refresh()
  }

  // Accept only a verified final result. Never persist a transcript.
  speechCheckIn() {
    this.phase = 'idle'
    const total = this.mode === 'C' ? ++this.cCount : ++this.bCount
    const time = clock()
    this.speechStatus = this.mode + ' 打卡成功  ' + time
    this.record(this.mode + ' · 第 ' + this.round + ' 轮 · ' + this.micName + '收音 · 打卡 ' + total + ' 次', time)
  }

  visibility(target: string, visible: boolean) {
    if (target === 'glasses') this.glassesVisible = visible
    const page = target === 'phone' ? '手机页' : '眼镜页'
    this.record(page + (visible ? '显示' : '隐藏'))
  }

  nextRound(source: '眼镜' | '手机') {
    if (this.phase !== 'idle') return
    this.round++
    this.count = 0
    this.last = ''
    this.bCount = 0
    this.cCount = 0
    this.mode = 'B'
    this.speechStatus = ''
    this.record(source + ' · 开始第 ' + this.round + ' 轮')
  }

  // Only the registered tool ever calls this. No UI action can fake an invocation.
  checkIn() {
    this.count++
    this.last = clock()
    this.record('A · 第 ' + this.round + ' 轮 · 调用 ' + this.count + ' 次', this.last)
    return { round: this.round, count: this.count, message: '星河打卡成功，本轮 ' + this.count + ' 次' }
  }

  private record(event: string, time = clock()) {
    const line = time + '   ' + event
    console.log('[VoiceTest] ' + line)
    this.history = [line, ...this.history].slice(0, maxEvents)
    this.refresh()
    if (!this.persistent) return
    const snapshot = { launch: this.launch, history: this.history }
    // Preserve event order without blocking the agent on disk I/O.
    this.saving = this.saving.then(() => storage.set(key, snapshot)).catch(() => {
      this.persistent = false
      this.refresh()
    })
  }
}

export const session = new TestSession()
