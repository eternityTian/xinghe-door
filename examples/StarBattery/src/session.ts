import { forget, isPaired, pair, query } from './battery'
import { listen } from './speech'

class Session {
  phase: 'idle' | 'speech' | 'reading' | 'pair' | 'forget' = 'idle'
  paired = false
  title = '请先配对手机'
  detail = '在雷鸟手机页输入配对码'
  private launchUntil = 0
  private readonly listeners = new Set<() => void>()
  private cancel?: () => void
  private generation = 0

  async load() {
    try {
      this.paired = await isPaired()
      if (this.paired) {
        this.title = '查询门锁电量'
        this.detail = '看到正在听后再说话'
        this.launchUntil = Date.now() + 10000
      }
    } catch {
      this.title = '配对记录不可用'
      this.detail = '请在手机上重新配对'
    }
  }

  subscribe(fn: () => void) {
    this.listeners.add(fn)
    fn()
    return () => { this.listeners.delete(fn) }
  }

  private show(title: string, detail: string) {
    this.title = title
    this.detail = detail
    for (const fn of this.listeners) fn()
  }

  visible(shown: boolean) {
    if (!shown) return this.stopGlasses()
    const left = this.launchUntil - Date.now()
    this.launchUntil = 0
    if (left > 0 && left <= 10000 && this.paired && this.phase === 'idle') this.voice()
  }

  pairPhone(pin: string) {
    if (this.phase !== 'idle') return
    this.launchUntil = 0
    if (!/^[0-9]{12}$/.test(pin))
      return this.show('请检查配对码', '请输入 12 位数字')
    this.phase = 'pair'
    this.show('正在配对', '请保持手机解锁')
    pair(pin, (ok, message) => {
      if (ok) this.paired = true
      this.phase = 'idle'
      this.show(ok ? '配对成功' : '配对未完成', message)
    })
  }

  async unpair() {
    if (this.phase !== 'idle' || !this.paired) return
    this.launchUntil = 0
    this.phase = 'forget'
    this.show('正在解除配对', '正在清除本机记录')
    try {
      await forget()
      this.paired = false
      this.phase = 'idle'
      this.show('已解除本机配对', '请同步在星河配对解除')
    } catch {
      this.phase = 'idle'
      this.show('解除失败', '请检查本机存储后再试')
    }
  }

  voice() {
    if (this.phase === 'speech' || this.phase === 'reading') return this.stopGlasses()
    if (this.phase !== 'idle' || !this.paired) return
    this.launchUntil = 0
    const turn = ++this.generation
    this.phase = 'speech'
    this.show('请说「查询门锁电量」', '正在准备')
    this.cancel = listen(status => {
      if (turn === this.generation && this.phase === 'speech') this.show(this.title, status)
    }, (matched, message) => {
      if (turn !== this.generation || this.phase !== 'speech') return
      this.cancel = undefined
      if (!matched) {
        this.phase = 'idle'
        return this.show('请再说一次', message)
      }
      this.phase = 'reading'
      this.show('正在查询门锁电量', '请靠近门锁，等待回执')
      this.cancel = query((reading, message) => {
        if (turn !== this.generation || this.phase !== 'reading') return
        this.cancel = undefined
        this.phase = 'idle'
        if (!reading) return this.show('未读到电量', message)
        this.show('门锁电量  ' + reading.percent + '%', reading.broadcast ? '广播参考' : '蓝牙实测')
      })
    })
  }

  stopGlasses() {
    if (this.phase !== 'reading' && this.phase !== 'speech') return
    const issued = this.phase === 'reading'
    this.generation++
    this.cancel?.()
    this.cancel = undefined
    this.phase = 'idle'
    this.show(issued ? '已停止等待' : '收音已取消', issued ? '请求可能已送达手机' : '按旋钮可以再听一次')
  }
}

export const session = new Session()
