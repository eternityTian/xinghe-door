import { storage } from 'rapp'
import { ping } from './transport'
import { listen } from './speech'
import { fingerprint, pair, query } from './battery'

const labels = { g: '眼镜旋钮', v: '眼镜语音', p: '手机自检' }
const key = 'link.records.v1'
function clock() {
  const now = new Date()
  return [now.getHours(), now.getMinutes(), now.getSeconds()].map(v => String(v).padStart(2, '0')).join(':')
}

class Session {
  phase: 'idle' | 'speech' | 'waiting' | 'pair' | 'reading' = 'idle'
  tag = ''
  private launchUntil = 0
  title = '准备发送'
  detail = '请先在手机启动「星河接收」'
  attempts = 0
  replies = 0
  history: string[] = []
  saved = true
  private listeners = new Set<() => void>()
  private save = Promise.resolve()
  private cancel?: () => void
  private current?: keyof typeof labels | 'battery' | 'pair'

  async load() {
    this.tag = await fingerprint()
    this.launchUntil = Date.now() + 10000
    this.title = this.tag ? '查询门锁电量' : '请先配对手机'
    this.detail = this.tag ? '看到正在听后再说话' : '请在「星河通信」手机页配对'
    try {
      const lines = await storage.get(key)
      if (Array.isArray(lines))
        this.history = lines.filter((s): s is string => typeof s === 'string').slice(0, 12)
    } catch { this.saved = false }
  }

  subscribe(fn: () => void) {
    this.listeners.add(fn)
    fn()
    return () => { this.listeners.delete(fn) }
  }

  private refresh() {
    for (const fn of this.listeners) fn()
  }

  private log(line: string) {
    const text = clock() + '  ' + line
    console.log('[LinkTest] ' + text)
    this.history = [text, ...this.history].slice(0, 12)
    this.refresh()
    const snapshot = this.history
    if (this.saved) this.save = this.save.then(() => storage.set(key, snapshot)).catch(() => {
      this.saved = false
      this.refresh()
    })
  }

  send(source: keyof typeof labels) {
    if (this.phase !== 'idle') return
    const glasses = source !== 'p'
    if (glasses) this.attempts++
    this.phase = 'waiting'
    this.current = source
    this.title = '等待手机回执'
    this.detail = labels[source] + '  ·  最多等待 5 秒'
    this.refresh()
    this.cancel = ping(source, result => {
      this.phase = 'idle'
      this.current = undefined
      this.cancel = undefined
      if (glasses && result.ok) this.replies++
      const tag = result.id ? '#' + result.id.slice(-6).toUpperCase() : '无编号'
      this.title = (glasses ? '眼镜' : '自检') + (result.ok ? '往返成功' : '未收到有效回执')
      this.detail = result.ok ? tag + '    ' + result.ms + ' ms    ' + clock() : result.message
      this.log(labels[source] + '  ' + tag + '  ' + (result.ok ? '成功  ' + result.ms + ' ms' : result.message))
    })
  }

  visible(shown: boolean) {
    if (!shown) {
      this.stopGlasses()
      return
    }
    const fresh = Date.now() < this.launchUntil
    this.launchUntil = 0
    // Once per new foreground launch, never on a later wake or a phone visibility change.
    if (fresh && this.tag && this.phase === 'idle') this.voice(true)
  }

  pairPhone() {
    if (this.phase !== 'idle') return
    this.phase = 'pair'
    this.current = 'pair'
    this.title = '正在配对手机'
    this.detail = '请保持「星河接收」运行'
    this.refresh()
    this.cancel = pair(async (ok, message) => {
      this.tag = await fingerprint()
      this.cancel = undefined
      this.current = undefined
      this.phase = 'idle'
      this.title = ok ? '配对已确认' : (this.tag ? '本机编号  ' + this.tag : '配对未完成')
      this.detail = message
      this.refresh()
    })
  }

  private readBattery() {
    this.phase = 'reading'
    this.current = 'battery'
    this.title = '正在查询门锁电量'
    this.detail = '请靠近门锁，等待蓝牙回执'
    this.refresh()
    this.cancel = query((percent, message) => {
      this.current = undefined
      this.phase = 'idle'
      this.cancel = undefined
      this.title = percent === null ? '未读到电量' : '门锁电量  ' + percent + '%'
      this.detail = percent === null ? message : '蓝牙实测    ·    ' + clock()
      this.log(percent === null ? '查询失败  ' + message : '本次查询  ' + percent + '%')
    })
  }

  voice(battery = false) {
    if (this.phase === 'speech') return this.stopGlasses()
    if (this.phase !== 'idle') return
    if (battery && !this.tag) {
      this.title = '请先配对手机'
      this.detail = '请在「星河通信」手机页配对'
      this.refresh()
      return
    }
    this.launchUntil = 0
    this.phase = 'speech'
    this.current = battery ? 'battery' : 'v'
    this.title = battery ? '请说「查询门锁电量」' : '语音打卡'
    this.detail = '正在准备'
    this.refresh()
    this.cancel = listen(status => {
      this.detail = status
      this.refresh()
    }, (matched, message) => {
      this.phase = 'idle'
      this.cancel = undefined
      this.current = undefined
      if (matched) return battery ? this.readBattery() : this.send('v')
      this.title = '语音未发送'
      this.detail = message
      this.log('语音未发送  ' + message)
    }, battery ? '查询门锁电量' : '打卡')
  }

  stopGlasses() {
    if (!this.current || this.current === 'p' || this.current === 'pair') return
    const issued = this.phase === 'reading'
    this.cancel?.()
    this.cancel = undefined
    this.current = undefined
    this.phase = 'idle'
    this.title = issued ? '已停止等待' : '本次已取消'
    this.detail = issued ? '已发出的请求请在手机核对' : '按旋钮可以再试一次'
    this.refresh()
  }
}

export const session = new Session()
