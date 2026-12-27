import { appContext, storage, type Timeout } from 'rapp'
import { coolingDown, forget, pairBinding, pair, request } from './door'
import { listen, validPhrase } from './speech'
import { AUTO_BUILD_ID } from './build-id'
import { acknowledge, pendingReceipt, remoteRequest } from './remote'
import { LoginRejected, probe, safeMessage, validGrant, type Grant, type Login } from './cloud'
import { readGrant, clearGrant, sealGrant } from './vault'
import { checkBle, saveBle, clearBle, readBle, resolveBle, type BleInfo, type BleEnrollment } from './ble'

const lastLaunch = 'door.lastLaunch.v1'
const settings = 'door.preferences.v2'
const unknown = '请现场核查，切勿重复提交'
const deviceBuild = /^[0-9a-f]{32}$/.test(AUTO_BUILD_ID)
type Route = 'bluetooth' | 'network'
type Preferences = {route: Route, phrase: string, autoFor: string}

function valid(value: unknown): value is Preferences {
  return !!value && typeof value === 'object' && 'route' in value &&
    (value.route === 'bluetooth' || value.route === 'network') &&
    'phrase' in value && validPhrase(value.phrase) && 'autoFor' in value && typeof value.autoFor === 'string'
}

class Session {
  phase: 'idle' | 'speech' | 'request' | 'sent' | 'pair' | 'settings' | 'probe' = 'idle'
  paired = false
  spent = false
  route: Route = 'bluetooth'
  phrase = '开锁'
  automatic = false
  pending = false
  networkLabel = ''
  bluetooth: BleInfo | null = null
  startupHint = false
  title = '请先设置开锁方式'
  detail = '请在手机的雷鸟 App 中设置'
  readonly deviceBuild = deviceBuild
  private binding = ''
  private pairId = ''
  private blePreview?: BleEnrollment
  private previewUntil = 0
  private preview?: Grant
  private previewTimer?: Timeout
  private readonly listeners = new Set<() => void>()
  private turn = 0
  private cancel?: () => void
  private autoUntil = 0
  private timer?: Timeout
  private watching = false
  private initialized = false

  get canSave() { return !!this.preview && this.previewLive() && validGrant(this.preview) }
  get bleTarget() { return this.previewLive() ? this.blePreview?.lease.alias ?? '' : '' }
  get previewLabel() { return this.preview?.alias ?? '' }
  get usable() { return !!this.binding && !this.pending }
  get pathName() { return this.route === 'bluetooth' ? '蓝牙' : '网络' }
  private tag() { return AUTO_BUILD_ID + '/' + this.route + '/' + this.binding }

  private previewLive() {
    const left = this.previewUntil - Date.now()
    return left > 0 && left <= 90000
  }

  private async readBluetooth() {
    this.pairId = await pairBinding()
    this.paired = !!this.pairId
    this.bluetooth = deviceBuild ? await readBle() : null
    // A new key enrollment or phone pairing invalidates prior automatic consent.
    if (this.route === 'bluetooth') this.binding = this.paired && this.bluetooth
      ? this.pairId + '/' + this.bluetooth.binding : ''
  }

  async inspectBluetooth() {
    // Opening the list while in network mode never changes the selected route.
    if (!deviceBuild || !this.onPhone() || this.phase !== 'idle' || this.route === 'bluetooth') return
    const turn = this.turn
    try {
      const [pair, info] = await Promise.all([pairBinding(), readBle()])
      if (turn !== this.turn || !this.onPhone() || this.phase !== 'idle' || this.route !== 'network') return
      this.paired = !!pair
      this.bluetooth = info
      for (const fn of this.listeners) fn()
    } catch { /* Pairing can be repaired from the same page. */ }
  }

  async load(emptyArgs: boolean) {
    const start = Date.now()
    try {
      const prefs = await storage.get(settings)
      if (prefs !== null && !valid(prefs)) throw new Error()
      this.route = prefs?.route ?? 'bluetooth'
      this.phrase = prefs?.phrase ?? '开锁'
      this.pending = await pendingReceipt()
      if (this.pending) return this.show('上次结果待核实', '请在手机网络页核对后解除暂停')
      if (this.route === 'network') {
        if (!deviceBuild) return this.show('网络模式已暂停', '请使用设备版并断开调试')
        const saved = await readGrant()
        if (!saved) return this.show('网络授权不可用', '请在手机重新验证')
        this.networkLabel = saved.grant.alias
        this.binding = saved.binding
      } else {
        if (!deviceBuild) return this.show('蓝牙模式已暂停', '请使用设备版并断开调试')
        await this.readBluetooth()
        if (!this.binding) {
          if (prefs?.autoFor) await this.save('bluetooth', this.phrase, false)
          if (!this.paired) return this.show('请先设置蓝牙开锁', this.bluetooth ?
            '在手机「星河开门」中配对星河助手' : '在手机「星河开门」中选锁并配对')
          return this.show('请配置蓝牙钥匙', '在手机「星河开门」中登录并选锁')
        }
      }
      this.automatic = deviceBuild && !!this.binding && prefs?.autoFor === this.tag()
      if (prefs?.autoFor && !this.automatic) await this.save(this.route, this.phrase, false)
      this.startupHint = true
      this.title = this.automatic ? '未自动提交' : '按旋钮开始收音'
      this.detail = this.automatic ? '请退出后从眼镜主页打开' : '请先将手机上的雷鸟 App 切到后台'
      if (await coolingDown()) {
        this.spent = true
        return this.show('近期已提交过请求', unknown)
      }
      const previous = await storage.get(lastLaunch)
      await storage.set(lastLaunch, start)
      if (emptyArgs && (previous === null || (typeof previous === 'number' && Number.isSafeInteger(previous) &&
        previous >= 0 && start - previous >= 10000))) this.autoUntil = start + 10000
    } catch {
      this.binding = ''
      this.automatic = false
      this.show('本机设置不可用', '请重新选择开锁方式')
    }
  }

  subscribe(fn: () => void) {
    this.listeners.add(fn)
    fn()
    return () => { this.listeners.delete(fn) }
  }

  private show(title: string, detail: string) {
    this.startupHint = false
    this.title = title
    this.detail = detail
    for (const fn of this.listeners) fn()
  }

  watch() {
    this.watching = true
    try { if (appContext.isSceneVisible('phone') !== false) this.disarm() }
    catch { this.stop() }
  }

  ready() {
    if (!this.watching) return this.stop()
    this.initialized = true
    this.check()
  }

  stop() {
    this.watching = this.initialized = false
    this.hideSettings()
    this.interrupt()
    if (!this.spent) this.show('已暂停', '请检查两端页面后重新打开')
  }

  private disarm() {
    this.autoUntil = 0
    if (this.timer !== undefined) clearTimeout(this.timer)
    this.timer = undefined
  }

  private visible() {
    if (!this.initialized || !this.watching || !this.usable) return false
    try {
      return appContext.isSceneVisible('glasses') === true && appContext.isSceneVisible('phone') === false
    } catch { return false }
  }

  private onPhone() {
    try { return this.watching && this.initialized && appContext.isSceneVisible('phone') === true }
    catch { return false }
  }

  changed(target: 'phone' | 'glasses', visible: boolean) {
    if (target === 'phone' && !visible) this.hideSettings()
    if ((target === 'glasses' && !visible) || (target === 'phone' && visible)) return this.interrupt()
    if (target === 'glasses') this.check()
  }

  private check() {
    if (!this.initialized || !this.autoUntil || this.timer !== undefined) return
    try {
      if (appContext.isSceneVisible('phone') !== false) return this.disarm()
      if (!appContext.isSceneVisible('glasses')) return
    } catch { return this.stop() }
    const left = this.autoUntil - Date.now()
    if (left < 1000 || left > 10000 || this.phase !== 'idle') return this.disarm()
    const until = this.autoUntil
    this.autoUntil = 0
    // Allow both scenes to report visibility before acting. Never re-arm on resume.
    if (!this.automatic) this.show('即将开始收音', '看到「正在听」后再说口令')
    else this.show('正在核对启动状态', '请保持眼镜页面可见')
    this.timer = setTimeout(() => {
      if (this.timer === undefined) return
      this.timer = undefined
      const remaining = until - Date.now()
      if (remaining < 0 || remaining > 9000 || !this.visible() || this.phase !== 'idle' || this.spent)
        return this.show('本次已暂停', '请从眼镜主页重新打开')
      if (this.automatic) this.submit(++this.turn, true)
      else this.voice()
    }, 1000)
  }

  private async save(route: Route, phrase: string, automatic: boolean) {
    if (!validPhrase(phrase) || (automatic && (!deviceBuild || route !== this.route || !this.usable)))
      throw new Error()
    await storage.set(settings, {route, phrase, autoFor:automatic ? this.tag() : ''})
    this.route = route
    this.phrase = phrase
    this.automatic = automatic
  }

  private async edit(task: () => Promise<string>, next?: () => string): Promise<boolean> {
    if (!this.onPhone() || this.phase !== 'idle') return false
    this.disarm()
    this.phase = 'settings'
    this.show('正在保存', '本次不会开锁')
    try {
      const result = await task()
      this.phase = 'idle'
      this.show(result, next?.() || '完全退出后从眼镜主页重新打开')
      return true
    } catch {
      this.phase = 'idle'
      this.binding = ''
      this.automatic = false
      this.show('设置未保存', '原设置可能仍有效，修复后再启动')
      return false
    }
  }

  useVoice(phrase: string) {
    const value = phrase.trim()
    if (!validPhrase(value)) {
      this.show('口令格式不合适', '请输入 2–12 个字符，只能用汉字、英文字母和数字，不能全是数字')
      return false
    }
    return this.edit(async () => {
      await this.save(this.route, value, false)
      return '语音口令已保存'
    })
  }

  enableAutomatic() {
    if (!deviceBuild || !this.usable) return this.show('未启用自动开锁', '请先完成配对和蓝牙钥匙配置，或验证网络授权')
    return this.edit(async () => {
      await this.save(this.route, this.phrase, true)
      return this.pathName + '已设为打开即开锁'
    })
  }

  useBluetooth(fresh = false) {
    if (!deviceBuild || !this.onPhone() || this.phase !== 'idle') return
    const enrollment = fresh && this.bleTarget ? this.blePreview : undefined
    if (fresh && !enrollment) return this.show('请重新验证', '未保存的蓝牙钥匙只保留 90 秒')
    return this.edit(async () => {
      this.dropPreview()
      await this.save('bluetooth', this.phrase, false)
      const saved = enrollment ? await saveBle(enrollment) : null
      await this.readBluetooth()
      if (saved && saved.binding !== this.bluetooth?.binding) throw new Error()
      this.pending = await pendingReceipt()
      if (this.pending) return '请先核实上次网络结果'
      if (!this.bluetooth) return this.paired ? '配对已完成' : '请先配置蓝牙钥匙'
      if (saved) return this.paired ? '蓝牙钥匙已保存' : '已保存，请配对助手'
      return this.paired ? '已选择蓝牙语音' : '蓝牙方式待配对'
    }, () => this.pending ? '请先在网络设置核实上一次结果' :
      !this.bluetooth ? '请在「蓝牙 · 星河助手」中登录通通锁并选锁' :
      !this.paired ? '请返回蓝牙设置，配对星河助手' : '首次使用请先在星河助手中演练')
  }

  pairPhone(pin: string) {
    if (this.phase !== 'idle' || !this.onPhone()) return
    this.disarm()
    if (!/^[0-9]{12}$/.test(pin)) return this.show('请检查开门配对码', '请输入 12 位数字')
    this.phase = 'pair'
    this.show('正在配对', '请保持手机解锁')
    pair(pin, (ok, message) => {
      this.phase = 'idle'
      if (!ok) return this.show('配对未完成', message)
      this.binding = ''
      this.paired = true
      this.automatic = false
      if (this.onPhone()) void this.useBluetooth()
      else this.show('配对已保存', '请在手机重新选择蓝牙')
    })
  }

  unpair() {
    return this.edit(async () => {
      await forget()
      this.paired = false
      this.pairId = ''
      if (this.route === 'bluetooth') {
        this.binding = ''
        await this.save('bluetooth', this.phrase, false)
      }
      return '请同时在星河助手解除配对'
    })
  }

  private dropPreview() {
    if (this.previewTimer !== undefined) clearTimeout(this.previewTimer)
    this.previewTimer = undefined
    this.preview = undefined
    this.blePreview = undefined
    this.previewUntil = 0
  }

  hideSettings() {
    const preview = !!(this.preview || this.blePreview)
    this.dropPreview()
    if (this.phase === 'probe') {
      this.turn++
      this.cancel?.()
      this.cancel = undefined
      this.phase = 'idle'
      this.show('检测已取消', '未保存新授权')
    } else if (preview) this.show('检测结果已清除', '未保存新授权')
  }

  async detect(form: Login, route: Route = 'network', onRejected?: (form: Login, hint: string) => void) {
    if (this.phase !== 'idle' || !this.onPhone()) return
    if (!deviceBuild) return this.show('请使用设备版', '请先断开调试连接')
    this.disarm()
    this.dropPreview()
    const turn = ++this.turn
    const controller = new AbortController()
    const timeout = setTimeout(() => controller.abort(), 30000)
    this.cancel = () => controller.abort()
    this.phase = 'probe'
    const local = route === 'bluetooth'
    this.show(local ? '正在查找电子钥匙' : '正在只读检测', local ? '仅核对账号和门锁权限' : '正在核对授权和远程连接')
    try {
      const enrollment = local ? await checkBle(form, controller.signal) : undefined
      const grant = local ? undefined : await probe(form, controller.signal)
      if (turn !== this.turn || !this.onPhone() || controller.signal.aborted) throw new Error()
      this.preview = grant
      this.blePreview = enrollment
      this.previewUntil = Date.now() + 90000
      this.previewTimer = setTimeout(() => this.hideSettings(), 90000)
      this.phase = 'idle'
      this.show(local ? '蓝牙钥匙核验通过' : '联网检测通过', '90 秒内可保存，尚未切换')
    } catch (error) {
      if (turn !== this.turn) return
      this.cancel = undefined
      this.phase = 'idle'
      const hint = safeMessage(error)
      if (onRejected && error instanceof LoginRejected && !controller.signal.aborted && this.onPhone()) {
        this.show('登录未通过', hint)
        if (turn === this.turn && this.onPhone()) onRejected(form, hint)
      } else {
        this.show(local ? '未保存蓝牙钥匙' : '未保存网络授权', hint)
      }
    } finally {
      clearTimeout(timeout)
      if (turn === this.turn) this.cancel = undefined
    }
  }

  clearBluetooth() {
    if (!deviceBuild) return
    return this.edit(async () => {
      this.dropPreview()
      if (this.route === 'bluetooth') {
        await this.save('bluetooth', this.phrase, false)
        this.binding = ''
      }
      this.bluetooth = null
      await clearBle()
      return '已清除本机蓝牙钥匙'
    })
  }

  async refreshBluetooth() {
    if (!deviceBuild || !this.onPhone() || this.phase !== 'idle' || !this.bluetooth) return
    this.disarm()
    this.dropPreview()
    const turn = ++this.turn
    const controller = new AbortController()
    const timeout = setTimeout(() => controller.abort(), 30000)
    this.cancel = () => controller.abort()
    this.phase = 'probe'
    this.show('正在同步蓝牙钥匙', '只读核验，不会开门')
    try {
      let failure = ''
      try { await resolveBle(this.bluetooth.binding, controller.signal, true) }
      catch (error) { failure = safeMessage(error) }
      if (turn !== this.turn) return
      const before = this.binding
      await this.readBluetooth()
      if (turn !== this.turn) return
      if (this.route === 'bluetooth' && this.binding !== before) {
        this.binding = ''
        await this.save('bluetooth', this.phrase, false)
        throw new Error()
      }
      if (turn !== this.turn) return
      this.phase = 'idle'
      this.show(failure ? '同步未完成' : '蓝牙钥匙已更新', failure || '本次没有开锁')
    } catch {
      if (turn !== this.turn) return
      this.phase = 'idle'
      this.show('钥匙状态已变化', '请在手机上重新核验蓝牙钥匙')
    } finally {
      clearTimeout(timeout)
      if (turn === this.turn) this.cancel = undefined
    }
  }

  async useNetwork(fresh: boolean) {
    if (!deviceBuild || this.phase !== 'idle' || !this.onPhone()) return
    const grant = fresh ? this.preview : undefined
    if (fresh && !this.canSave) return this.show('请重新检测', '检测结果仅保留 90 秒')
    this.dropPreview()
    return this.edit(async () => {
      const expected = grant ? await sealGrant(grant) : undefined
      const saved = await readGrant()
      if (expected && saved?.binding !== expected) throw new Error()
      if (!saved) {
        if (this.route === 'network') {
          this.binding = this.networkLabel = ''
          await this.save('network', this.phrase, false)
        }
        return '请先验证网络授权'
      }
      await this.save('network', this.phrase, false)
      this.binding = saved.binding
      this.networkLabel = saved.grant.alias
      this.pending = await pendingReceipt()
      return this.pending ? '请先核实上次结果' : '已选择网络语音'
    })
  }

  clearNetwork() {
    return this.edit(async () => {
      this.dropPreview()
      if (this.route === 'network') {
        await this.save('network', this.phrase, false)
        this.binding = ''
      }
      await clearGrant()
      this.networkLabel = ''
      return '已清除本地网络授权'
    })
  }

  confirmChecked() {
    if (!this.pending) return
    return this.edit(async () => {
      await this.save(this.route, this.phrase, false)
      await acknowledge()
      this.pending = await pendingReceipt()
      if (this.pending) return '请稍后核实'
      if (this.route === 'network') {
        const saved = await readGrant()
        this.binding = saved?.binding ?? ''
        this.networkLabel = saved?.grant.alias ?? ''
      } else {
        await this.readBluetooth()
      }
      return '核实完成，自动模式已关闭'
    })
  }

  voice() {
    if (this.phase === 'speech') return this.interrupt()
    if (this.phase !== 'idle' || !this.usable || this.spent || this.automatic) return
    this.disarm()
    if (!this.visible()) return this.show('未启动收音', '请保留眼镜页面，将手机应用切到后台')
    const turn = ++this.turn
    const allowed = () => turn === this.turn && this.visible()
    this.phase = 'speech'
    this.show('请说设定口令', '正在准备眼镜麦克风')
    this.cancel = listen(status => {
      if (turn === this.turn && this.phase === 'speech') this.show(this.title, status)
    }, (matched, message) => {
      if (turn !== this.turn || this.phase !== 'speech') return
      this.cancel = undefined
      if (!matched || !allowed()) {
        this.phase = 'idle'
        return this.show('未发送请求', matched ? '页面已切换' : message)
      }
      this.submit(turn, false)
    }, allowed, this.phrase)
  }

  private submit(turn: number, automatic: boolean) {
    const allowed = () => turn === this.turn && this.visible()
    if (!allowed() || this.spent || this.automatic !== automatic) return
    const issued = Date.now()
    const network = this.route === 'network'
    this.phase = 'request'
    this.show(network ? '正在核对网络授权' : '正在核对蓝牙钥匙', '请保持眼镜页面可见')
    const committed = (test: boolean) => {
      if (turn !== this.turn || this.phase !== 'request') return
      this.spent = true
      this.phase = 'sent'
      this.show(test ? '已提交演练请求' : '已提交开锁请求', network ? '正在等待云端回执' : '正在等待手机回执')
    }
    const done = (code: number | null, detail: string) => {
      if (turn !== this.turn) return
      this.cancel = undefined
      this.phase = 'idle'
      if (code === 1) this.show('开锁指令成功', detail)
      else if (code === 2) this.show('演练成功', '未开锁，请在助手核对门锁')
      else if (code === -4) {
        if (network) this.pending = true
        this.show('结果未知', detail)
      } else this.show(code === null ? '本次未提交' : '本次未执行', detail)
    }
    if (network) {
      this.cancel = remoteRequest(this.binding, allowed, () => committed(false), done, issued).cancel
      return
    }
    const target = this.bluetooth
    const expectedPair = this.pairId
    if (!deviceBuild || !target || !expectedPair || this.binding !== expectedPair + '/' + target.binding)
      return done(null, '请先配置蓝牙钥匙并配对')
    const controller = new AbortController()
    const timeout = setTimeout(() => controller.abort(), 12000)
    this.cancel = () => controller.abort()
    void resolveBle(target.binding, controller.signal).then(lease => {
      if (turn !== this.turn || this.phase !== 'request') return
      const elapsed = Date.now() - issued
      if (!allowed() || controller.signal.aborted || elapsed < 0 || elapsed >= 12000 ||
          this.bluetooth !== target || target.mac !== lease.mac || lease.expiresAt <= Date.now())
        return done(null, '已取消或核验超时，请重新打开')
      this.show('正在核对手机待命', '请保持眼镜页面可见')
      this.cancel = request(allowed, (_, mode) => committed(mode === 'TEST'), done,
        Date.now(), automatic, lease, expectedPair).cancel
    }).catch(error => {
      if (turn === this.turn && this.phase === 'request') done(null, safeMessage(error))
    }).finally(() => clearTimeout(timeout))
  }

  private interrupt() {
    const waiting = this.timer !== undefined
    this.disarm()
    if (this.phase !== 'speech' && this.phase !== 'request' && this.phase !== 'sent') {
      if (waiting) this.show('本次已暂停', '请从眼镜主页重新打开')
      return
    }
    const issued = this.phase === 'sent'
    this.turn++
    this.cancel?.()
    this.cancel = undefined
    this.phase = 'idle'
    if (issued && this.route === 'network') this.pending = true
    if (issued) this.show('结果未知', unknown)
    else this.show('本次已取消', '未提交开锁请求')
  }
}

export const session = new Session()
