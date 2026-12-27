import { appContext, Button, Color, Column, Dimension, Row, Scroll, Space, state, Text, TextField, UIScene, Navigation, navigationController, type DesignTokenOverrides, type State, type Timeout, type UI } from 'rapp'
import { validateLogin, type Login } from './cloud'
import { session } from './session'
import { recentRemote } from './remote'

const full = Dimension.percent(1)
const green = 0x44ff66
const ink = 0x182a42
const mint = 0x9edafc
const muted = 0x48617b
const draftLifetime = 120_000

export class GlassesScene extends UIScene {
  protected override designToken(): DesignTokenOverrides {
    return {
      colors:{disabledContentColor:Color.argb(0x3344ff66),focusColor:green,onFocusContainerColor:green},
      typography:{button:{fontSize:22}},
      components:{button:{secondary:{
        contentColor:green,containerColor:0x000000,
        focusedContainerColor:Color.argb(0x6644ff66),disabledContainerColor:0x000000,
      }}},
    }
  }

  private readonly summary = state('')
  private readonly title = state('')
  private readonly detail = state('')
  private readonly action = state('')
  private readonly disabled = state(false)

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      this.summary.set('星河开门    ·    ' + (session.phase === 'speech' ? '眼镜收音' : session.pathName))
      this.title.set(session.title)
      this.detail.set(session.detail)
      this.action.set(session.phase === 'speech' ? '取消收音' : session.phase === 'request' ||
        session.phase === 'sent' ? '请等待' : session.spent ? '本轮已结束' :
        !session.usable ? '请在手机设置' : session.automatic ? '打开即开锁' : '按旋钮收音')
      this.disabled.set(!session.usable || session.spent || session.automatic ||
        (session.phase !== 'idle' && session.phase !== 'speech'))
    }))
    this.container.registerSceneCleanup(() => session.stop())
    try {
      this.container.registerSceneCleanup(appContext.onSceneVisibilityChanged(({target, visible}) => {
        session.changed(target, visible)
      }))
      session.watch()
    } catch { session.stop() }
  }

  protected override buildContent(): UI {
    return Column({align:'center', justify:'center'}, [
      Text({str:this.summary, gravity:'center', maxLines:1})
        .style({width:full,height:30,fontSize:22,textColor:green}),
      Space(8),
      Text({str:this.title, gravity:'center', maxLines:1})
        .style({width:full,height:36,fontSize:26,textColor:green}),
      Text({str:this.detail, gravity:'center', maxLines:2})
        .style({width:full,height:60,fontSize:22,textColor:green}),
      Space(14),
      Button({label:this.action,disabled:this.disabled}).design({kind:'secondary'})
        .style({width:190,height:46,fontSize:22,textColor:green,focusable:true,borderRadius:10,
          background:{normal:0x000000,focused:Color.argb(0x6644ff66),disabled:0x000000}})
        .onClick(() => session.voice()),
    ]).style({width:full,height:full,padding:{left:16,right:16,top:8,bottom:8},background:0x000000})
  }
}

function heading(str: string): UI {
  return Text({str}).style({width:full,fontSize:18,textColor:ink})
}
function note(str: string | State<string>): UI {
  return Text({str}).style({width:full,fontSize:14,textColor:muted})
}
function keyTime(time: number) {
  const d = new Date(time)
  const pad = (v: number) => String(v).padStart(2,'0')
  return (d.getMonth()+1) + ' 月 ' + d.getDate() + ' 日 ' + pad(d.getHours()) + ':' + pad(d.getMinutes())
}
function routeLink(label: string, hint: string, disabled: State<boolean>, open: () => void): UI {
  return Row({align:'center',justify:'between'}, [
    Text({str:label}).style({fontSize:16,textColor:ink}),
    Text({str:hint}).style({fontSize:14,textColor:0x17588d}),
  ]).style({width:full,height:54,padding:{left:14,right:14},borderRadius:12,disabled,
    background:{normal:0xffffff,focused:0xd8eafa,disabled:0xe2e8ed}})
    .onClick(() => { if (!disabled.get()) open() })
}
function primary(label: string | State<string>, disabled: State<boolean>, run: () => void): UI {
  return Button({label,disabled}).design({kind:'primary'})
    .style({width:full,height:48,fontSize:16,borderRadius:14,textColor:0xffffff,
      background:{normal:0x175c9b,focused:0x174478,disabled:0x7a8fa5}}).onClick(run)
}
function secondary(label: string | State<string>, disabled: State<boolean>, run: () => void): UI {
  return Button({label,disabled}).design({kind:'secondary'})
    .style({width:full,height:46,fontSize:16,borderRadius:14,textColor:ink,
      background:{normal:0xdfeaf5,focused:0xcbdcf1,disabled:0xe2e8ed}}).onClick(run)
}
function loginField(label: string, placeholder: string, obscureText: boolean) {
  return {label, placeholder, obscureText, bind:state(''), caption:state(label), color:state<number>(muted)}
}

export class PhoneScene extends UIScene {
  // The host paints Button's label in a separate slot. Styling the outer row
  // alone leaves it with the dark theme's default foreground on some phones.
  protected override designToken(): DesignTokenOverrides {
    return {components:{
      button:{
        primary:{contentColor:0xffffff,containerColor:0x175c9b},
        secondary:{contentColor:ink,containerColor:0xdfeaf5},
      },
      textField:{contentColor:ink,placeholderColor:muted,containerColor:0xffffff},
    }}
  }
  private readonly nav = navigationController({initialRoute:'home'})
  private readonly status = state('')
  private readonly title = state('')
  private readonly detail = state('')
  private readonly busy = state(false)
  private readonly notReady = state(true)
  private readonly cannotSave = state(true)
  private readonly cannotAck = state(true)
  private readonly pin = state('')
  private readonly triggerHint = state('')
  private readonly fields = {
    alias:loginField('锁别名','通通锁中的完整锁别名',false),
    clientId:loginField('应用编号','通通锁中国站应用 clientId',true),
    clientSecret:loginField('应用密钥','同一应用 clientSecret',true),
    username:loginField('持钥账号','11 位大陆手机号或邮箱',false),
    password:loginField('登录密码','通通锁 App 登录密码',true),
  }
  private readonly fieldNames = Object.keys(this.fields) as (keyof Login)[]
  private showErrors = false
  private draftExpiry?: {since: number, timer: Timeout, retry: boolean}
  private readonly autoLabel = state('')
  private readonly autoNote = state('')
  private readonly active = state('')
  private readonly verify = state('')
  private readonly networkResult = state('')
  private readonly bleResult = state('')
  private readonly bleStatus = state('')
  private readonly rehearsalHint = state('')
  private readonly blePair = state('')
  private readonly cannotSaveBle = state(true)
  private readonly noBle = state(true)
  private readonly bleSave = state('')
  private readonly recent = state('')
  private receiptRead = 0
  private readonly noProbe = state(false)
  private readonly info = state('')

  private feedback(text: string) {
    this.bleResult.set(text)
    this.networkResult.set(text)
  }

  private clearDraft() {
    if (this.draftExpiry) clearTimeout(this.draftExpiry.timer)
    this.draftExpiry = undefined
    this.showErrors = false
    for (const field of Object.values(this.fields)) {
      field.bind.set('')
      field.caption.set(field.label)
      field.color.set(muted)
    }
  }

  private reset() {
    this.pin.set('')
    this.clearDraft()
    session.hideSettings()
    this.feedback('')
  }

  private startExpiry(retry: boolean) {
    const since = Date.now()
    const timer = setTimeout(() => {
      if (this.draftExpiry?.timer === timer) this.expire()
    }, draftLifetime)
    this.draftExpiry = {since, timer, retry}
  }

  private expire() {
    this.clearDraft()
    this.feedback('已超时，输入已清空。请重新填写。')
  }

  // A suspended host can defer timers. Recheck before editing or submitting too.
  private expired() {
    if (!this.draftExpiry) return false
    const elapsed = Date.now() - this.draftExpiry.since
    if (elapsed >= 0 && elapsed < draftLifetime) return false
    this.expire()
    return true
  }

  private phoneVisibility(visible: boolean) {
    const expiry = this.draftExpiry
    if (!visible) {
      this.pin.set('')
      if (expiry?.retry) {
        this.clearDraft()
        this.feedback('已切出页面，重试信息已清空。')
      } else if (!expiry && Object.values(this.fields).some(field => field.bind.get())) {
        this.startExpiry(false)
      }
    } else if (expiry && !this.expired() && !expiry.retry) {
      // Only a never-submitted draft gets a fresh window on each trip.
      clearTimeout(expiry.timer)
      this.draftExpiry = undefined
    }
  }

  private receipt() {
    const id = ++this.receiptRead
    void recentRemote().then(text => {
      if (this.receiptRead === id) this.recent.set(text)
    }).catch(() => {})
  }

  private login(): Login {
    const f = this.fields
    return {alias:f.alias.bind.get(), clientId:f.clientId.bind.get(), clientSecret:f.clientSecret.bind.get(),
      username:f.username.bind.get(), password:f.password.bind.get()}
  }

  private validate(form: Login) {
    const {errors} = validateLogin(form)
    for (const key of this.fieldNames) {
      const field = this.fields[key]
      field.caption.set(errors[key] || field.label)
      field.color.set(errors[key] ? 0xb42318 : muted)
    }
    const error = Object.values(errors).find(Boolean)
    this.showErrors = !!error
    const limit = this.draftExpiry?.retry ? '登录未通过后，输入最多保留 2 分钟，切屏即清空。' : ''
    this.feedback(error ? '未提交，输入已保留。' + error + '。' + limit : limit)
    return !error
  }

  private editField() {
    if (this.busy.get() || this.expired()) return
    // A previous result must never be saved after editing the target or account.
    session.hideSettings()
    if (this.showErrors) this.validate(this.login())
    else if (!this.draftExpiry?.retry) this.feedback('')
  }

  private detect(route: 'bluetooth' | 'network') {
    if (this.busy.get() || this.expired()) return
    session.hideSettings()
    const form = this.login()
    if (!this.validate(form)) return
    this.clearDraft()
    void session.detect(form, route, (values, hint) => {
      this.startExpiry(true)
      for (const key of this.fieldNames) this.fields[key].bind.set(values[key])
      this.feedback('登录未通过。' + hint + '。可直接修改，输入仅在本页保留 2 分钟，切屏即清空。')
    })
  }

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      const busy = session.phase !== 'idle'
      const network = session.route === 'network'
      this.status.set(session.pathName + '    /    ' + (session.automatic ? '打开即开锁' : '语音口令'))
      this.triggerHint.set(session.automatic ? '从眼镜打开应用即可开锁。要恢复语音模式，请编辑并保存口令。' :
        '眼镜显示「正在听」后，只说「' + session.phrase + '」。最多收音 15 秒，短按旋钮可取消。')
      const ready = session.startupHint
      const showFormHint = ready || session.title === '请先设置蓝牙开锁' || session.title === '请配置蓝牙钥匙'
      this.title.set(ready ? (network ? '网络授权已保存' : '蓝牙钥匙已保存') : session.title)
      this.detail.set(ready ? (network ? '请核对门锁和触发方式' : '请确认星河助手已开启待命') : session.detail)
      this.busy.set(busy)
      this.notReady.set(busy || !session.usable || session.automatic || !session.deviceBuild)
      this.autoLabel.set(session.automatic ? '已启用打开即开锁' : '设置' + session.pathName + '打开即开锁')
      this.autoNote.set(network ? '即使你不在家，误启动也可能远程开门。网络模式没有距离限制，星河助手的演练、通知和停止待命均不生效。' :
        '手机在门锁附近且星河助手已启用真实蓝牙开锁时，误启动也可能开门。请先在助手中演练。')
      const ble = session.bluetooth
      const target = ble ? '「' + ble.alias + '」 · 尾号 ' + ble.mac.replace(/:/g,'').slice(-4) : ''
      this.bleStatus.set(ble ? target + (ble.expiresAt > Date.now() ? '\n离线可用至 ' + keyTime(ble.expiresAt) :
        '\n缓存已到期，下次开锁需联网核验') : '先登录通通锁，查找并保存一把电子钥匙。无需网关。')
      this.blePair.set(session.paired ? '本机已配对。若助手显示未配对，请在两端解除配对后重试。' :
        '在星河助手点「眼镜配对」，生成并复制配对码。90 秒内回到这里粘贴并确认。请勿分享配对码。')
      this.rehearsalHint.set(network ? '当前仍是网络模式，打开眼镜应用可能真实开门。先保存蓝牙钥匙或点「切换到蓝牙语音」，确认顶部显示蓝牙后再演练。' :
        '首次使用先保存钥匙，再配对助手。配对后，在星河助手点「开始演练 · 不开门」，再从眼镜主页打开星河开门。')
      this.active.set(network ? (session.networkLabel ? '网络目标    ' + session.networkLabel : '网络授权待验证') :
        session.paired ? (ble ? '蓝牙   ' + target : '已配对 · 请设置蓝牙钥匙') :
          ble ? '请先配对星河助手' : '首次使用请先选锁，再配对助手')
      this.cannotSaveBle.set(busy || !session.bleTarget)
      this.noBle.set(busy || !ble || !session.deviceBuild)
      this.bleSave.set(session.bleTarget ? '保存「' + session.bleTarget + '」并使用蓝牙' : '加密保存并使用蓝牙')
      this.bleResult.set(session.bleTarget ? '已找到「' + session.bleTarget + '」。请在 90 秒内核对并保存。' :
        showFormHint ? '查找后请核对锁别名，再保存钥匙。' : session.title + ' · ' + session.detail)
      this.cannotSave.set(busy || !session.canSave)
      this.cannotAck.set(busy || !session.pending)
      if (!busy && this.receiptRead > 0) this.receipt()
      this.noProbe.set(busy || !session.deviceBuild)
      this.verify.set(session.phase === 'probe' ? '正在检测' : '只读检测 · 不开锁')
      this.networkResult.set(session.previewLabel ? '已验证「' + session.previewLabel + '」，90 秒内可保存。' :
        showFormHint ? '检测不会开锁，也不会切换当前方式。' : session.title + ' · ' + session.detail)
      this.info.set(!session.deviceBuild ? '开发构建已停用开锁和账号验证，请使用设备版。' :
        session.pending ? '请现场核实门锁状态，再到「网络 · 远程开锁」解除暂停。' : '切换方式会恢复语音模式。设置后请退出应用，再从眼镜主页打开。')
    }))
    this.container.registerSceneCleanup(() => this.reset())
    this.container.registerSceneCleanup(appContext.onSceneVisibilityChanged(({target, visible}) => {
      if (target === 'phone') this.phoneVisibility(visible)
    }))
  }

  private summary(): UI {
    return Column({}, [
      Text({str:this.status}).style({width:full,fontSize:14,textColor:mint}),
      Space(8),
      Text({str:this.title}).style({width:full,fontSize:21,textColor:0xffffff}),
      Space(6),
      Text({str:this.detail}).style({width:full,fontSize:14,textColor:mint}),
    ]).style({width:full,padding:18,background:ink,borderRadius:18})
  }

  private home(): UI {
    return Scroll({}, [
      Column({}, [
        Text({str:'星河开门'}).style({fontSize:25,textColor:ink}),
        Space(14), this.summary(), Space(18),
        heading('开锁方式'), Space(6), note(this.active), Space(10),
        routeLink('蓝牙   ·   星河助手', '钥匙和配对  ›', this.busy, () => {
          this.nav.push('bluetooth')
          void session.inspectBluetooth()
        }),
        Space(8),
        routeLink('网络   ·   远程开锁', '联网检测  ›', this.busy, () => this.nav.push('network')),
        Space(8), note('蓝牙锁远程开锁需要在线网关，尚未完成全流程实测。'),
        Space(8), note(this.info), Space(20),
        heading('触发方式'), Space(8),
        note(this.triggerHint), Space(10),
        routeLink('语音口令', '编辑  ›', this.busy, () => this.nav.push('phrase')),
        Space(10), secondary(this.autoLabel,this.notReady,() => this.nav.push('auto')),
        Space(12), note('「打开即开锁」不收音。更新应用、重新配对或重新授权后需再次启用。'),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private phraseEditor(): UI {
    // The phone IME can cover the lower half of the scene without resizing it.
    // Keep the draft scoped to this route and all actions above the keyboard.
    const draft = state(session.phrase)
    const hint = state('输入 2–12 个字符，可用汉字、英文字母和数字。不能全是数字，不能含空格或标点。')
    const save = async () => {
      if (this.busy.get()) return
      const entry = this.nav.current()
      const saved = await session.useVoice(draft.get())
      if (this.nav.current().key !== entry.key) return
      if (saved) this.nav.pop()
      else hint.set(session.title + '。' + session.detail)
    }
    return Scroll({}, [
      Column({}, [
        heading('语音口令'), Space(12),
        TextField({bind:draft,placeholder:'例如 芝麻开门',maxLength:24,autoCorrect:false,
          imeAction:'done',softKeyboard:'auto',readOnly:this.busy})
          .style({width:full,height:52,fontSize:18,textColor:ink,placeholderColor:muted,
            padding:12,background:0xffffff,borderRadius:12}),
        Space(8), note(hint), Space(12),
        note(session.automatic ? '保存后将关闭「打开即开锁」，改为说口令开锁。' : '保存后，下次从眼镜打开应用时使用新口令。'),
        Space(14), primary('保存并使用语音口令',this.busy,() => { void save() }),
        Space(10), secondary('取消',this.busy,() => this.nav.pop()),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private bluetooth(): UI {
    return Scroll({}, [
      Column({}, [
        secondary('返回设置',this.busy,() => this.nav.pop()), Space(14), this.summary(), Space(18),
        note(this.rehearsalHint), Space(14),
        heading('蓝牙电子钥匙'), Space(8), note(this.bleStatus), Space(12),
        routeLink('登录通通锁并选锁', '钥匙设置  ›',this.busy,()=>this.nav.push('bleKey')),
        Space(10), secondary('立即同步蓝牙钥匙',this.noBle,() => { void session.refreshBluetooth() }),
        Space(10), secondary('切换到蓝牙语音',this.noBle,() => { void session.useBluetooth() }),
        Space(20), heading('配对星河助手'), Space(8),
        note('请在同一台 Android 手机上安装「星河助手」。在 GitHub 搜索 eternityTian/xinghe-door，进入 Releases 下载 APK。'),
        Space(8), note(this.blePair),
        Space(10),
        TextField({bind:this.pin,placeholder:'12 位开门配对码',keyboardType:'number',imeAction:'done',
          obscureText:true,maxLength:12,autoCorrect:false,softKeyboard:'auto',readOnly:this.busy})
          .style({width:full,height:48,fontSize:17,textColor:ink,padding:12,background:0xffffff,borderRadius:12}),
        Space(10),
        primary('确认配对',this.busy,() => {
          const pin = this.pin.get()
          this.pin.set('')
          session.pairPhone(pin)
        }),
        Space(14), secondary('解除本机配对',this.busy,() => this.nav.push('forget')),
        Space(10), secondary('清除本机蓝牙钥匙',this.noProbe,() => this.nav.push('clearBle')),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private input(key: keyof Login): UI {
    const {bind, placeholder, obscureText, caption, color} = this.fields[key]
    return Column({}, [
      Space(10), Text({str:caption}).style({width:full,fontSize:14,textColor:color}), Space(4),
      TextField({bind, placeholder, obscureText, maxLength:256, autoCorrect:false,
        softKeyboard:'auto', readOnly:this.busy})
        .style({width:full,height:48,fontSize:16,textColor:ink,placeholderColor:muted,
          padding:12,background:0xffffff,borderRadius:12})
        .onEvent('textChange', () => this.editField()),
    ]).style({width:full})
  }

  private credentials(): UI {
    return Column({}, [
      this.input('alias'), this.input('clientId'), this.input('clientSecret'),
      this.input('username'), this.input('password'),
    ]).style({width:full})
  }

  private bleKey(): UI {
    return Scroll({}, [
      Column({}, [
        secondary('返回蓝牙设置',this.busy,() => this.nav.pop()), Space(18),
        heading('选择蓝牙门锁'), Space(8),
        note('仅支持限期授权管理员钥匙。请按通通锁 App 中的名称填写完整锁别名。'),
        Space(6), note('应用编号和密钥来自你在通通锁开放平台中国站创建的应用。大陆手机号可带 +86。请勿输入门锁密码。'),
        Space(6), note('请先断开调试和抓包。提交前可切屏复制，每次请在 2 分钟内返回。'),
        this.credentials(),
        Space(12), primary('查找电子钥匙 · 不开锁',this.noProbe,() => this.detect('bluetooth')),
        Space(10), Text({str:this.bleResult}).style({width:full,fontSize:16,textColor:ink}),
        Space(12), note('保存会替换本机原蓝牙钥匙并恢复语音模式。密码、应用密钥和刷新令牌不保存。'),
        Space(8), note('雷鸟 App 在本机加密保存电子钥匙和访问令牌。加密密钥与密文都在该应用内，完整数据泄露可能影响账号下的其他锁。'),
        Space(12), primary(this.bleSave,this.cannotSaveBle,() => { void session.useBluetooth(true) }),
        Space(10), secondary('清空输入',this.busy,() => this.reset()),
        Space(16), heading('离线使用'), Space(8),
        note('钥匙最多缓存 24 小时。距上次核验满 4 小时后，下次使用时尝试联网更新。离线期间无法及时发现撤权。令牌到期需重新登录。'),
        Space(8), note('切屏或退出本页会取消查找，清除未保存的结果。'),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private network(): UI {
    this.receipt()
    return Scroll({}, [
      Column({}, [
        secondary('返回设置',this.busy,() => this.nav.pop()), Space(18),
        heading('门锁联网检测'), Space(8),
        note('网络开锁尚未完成全流程实测。蓝牙锁需要在线网关和远程权限。仅打开「远程开锁」开关无法让门锁联网。'),
        Space(6), note('检测只读取钥匙信息和门锁电量。检测通过也无法保证远程开锁成功。'),
        Space(6), note('请先断开调试和抓包。用自己的通通锁开放平台中国站应用和持钥账号登录，切勿填门锁密码。提交前切屏复制请在 2 分钟内返回。'),
        this.credentials(),
        Space(12), primary(this.verify,this.noProbe,() => this.detect('network')),
        Space(10), Text({str:this.networkResult}).style({width:full,fontSize:16,textColor:ink}),
        Space(10), secondary('清空输入',this.busy,() => this.reset()),
        Space(10), note('通过后 90 秒内可选择保存。切屏会取消进行中的检测并清除未保存的检测结果。'),
        Space(18), heading('保存到本机'), Space(6),
        note('加密保存访问令牌、应用编号和目标信息。密码、应用密钥和刷新令牌不保存。令牌到期后需重新登录。'),
        Space(8), note('加密密钥与密文都在雷鸟 App 内，完整数据泄露可能影响账号下的其他锁。保存后，下次口令匹配会真实远程开锁。'),
        Space(12), primary('加密保存并切换到网络语音',this.cannotSave,() => { void session.useNetwork(true) }),
        Space(20), heading('管理网络开锁'), Space(6),
        note('网络方式无需星河助手。在助手中演练或停止待命都无法阻止远程开锁。'),
        Space(8), note(this.recent),
        Space(10), secondary('用已存授权切换到网络语音',this.noProbe,() => { void session.useNetwork(false) }),
        Space(10), secondary('已现场核实，解除暂停',this.cannotAck,() => { void session.confirmChecked() }),
        Space(10), secondary('清除本地网络授权',this.busy,() => this.nav.push('clear')),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private automatic(): UI {
    return Scroll({}, [
      Column({}, [
        this.summary(), Space(22),
        heading('开启后不再需要口令'), Space(10), note(this.active), Space(12), note(this.autoNote),
        Space(12), note('眼镜应用启动后会直接提交一次开锁请求。系统无法确认谁按了旋钮，应用重启也可能触发。请先断开调试。自动上锁无法关上已被推开的门。'),
        Space(20), primary('确认启用' + session.pathName + '打开即开锁',this.notReady,() => {
          this.nav.pop()
          void session.enableAutomatic()
        }),
        Space(10), secondary('取消',this.busy,() => this.nav.pop()),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private remove(kind: 'network' | 'pair' | 'ble'): UI {
    const network = kind === 'network', ble = kind === 'ble'
    return Column({}, [
      heading(network ? '清除网络授权？' : ble ? '清除本机蓝牙钥匙？' : '解除本机配对？'), Space(12),
      note(network ? '只清除本机保存的网络授权，不会撤销云端令牌，也不会自动改走蓝牙。' :
        ble ? '删除本机蓝牙钥匙及其访问令牌，保留助手配对和独立的网络授权。恢复时需重新登录。' :
        '只清除雷鸟端的蓝牙配对，保留蓝牙钥匙。请同时在星河助手解除配对。'),
      Space(20), secondary('取消',this.busy,() => this.nav.pop()), Space(10),
      primary(network ? '确认清除授权' : ble ? '确认清除蓝牙钥匙' : '确认解除配对',this.busy,() => {
        this.nav.pop()
        if (network) void session.clearNetwork()
        else if (ble) void session.clearBluetooth()
        else void session.unpair()
      }),
    ]).style({width:full,height:full,padding:20,background:0xf1f5f8})
  }

  protected override buildContent(): UI {
    return Navigation({controller:this.nav,keepAliveDepth:0}, {
      home:() => this.home(),
      phrase:() => this.phraseEditor(),
      bluetooth:() => this.bluetooth(),
      network:() => this.network(),
      auto:() => this.automatic(),
      bleKey:() => this.bleKey(),
      forget:() => this.remove('pair'),
      clear:() => this.remove('network'),
      clearBle:() => this.remove('ble'),
    }).onEvent('change', () => this.reset()).style({width:full,height:full})
  }
}
