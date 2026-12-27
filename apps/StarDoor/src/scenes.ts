import { appContext, Button, Color, Column, Dimension, Row, Scroll, Space, state, Text, TextField, UIScene, Navigation, navigationController, type DesignTokenOverrides, type State, type Timeout, type UI } from 'rapp'
import { session } from './session'
import { recentRemote } from './remote'

const full = Dimension.percent(1)
const green = 0x44ff66
const ink = 0x182a42
const mint = 0x9edafc
const muted = 0x48617b
const draftLifetime = 120_000

export class GlassesScene extends UIScene {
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
        .style({width:full,height:30,fontSize:20,textColor:green}),
      Space(8),
      Text({str:this.title, gravity:'center', maxLines:1})
        .style({width:full,height:48,fontSize:32,textColor:green}),
      Text({str:this.detail, gravity:'center', maxLines:2})
        .style({width:full,height:54,fontSize:20,textColor:green}),
      Space(14),
      Button({label:this.action,disabled:this.disabled}).design({kind:'secondary'})
        .style({width:190,height:46,fontSize:20,textColor:green,focusable:true,borderRadius:10,
          background:{normal:0x000000,focused:Color.argb(0x6644ff66),disabled:0x000000}})
        .onClick(() => session.voice()),
    ]).style({width:full,height:full,padding:{left:10,right:10,top:6,bottom:6},background:0x000000})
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
function field(bind: State<string>, placeholder: string, obscureText: boolean, readOnly: State<boolean>): UI {
  return TextField({bind, placeholder, obscureText, maxLength:256, autoCorrect:false, softKeyboard:'auto', readOnly})
    .style({width:full,height:48,fontSize:16,textColor:ink,placeholderColor:muted,padding:12,background:0xffffff,borderRadius:12})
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
  private readonly appId = state('')
  private readonly secret = state('')
  private readonly account = state('')
  private readonly password = state('')
  private readonly alias = state('')
  private draftExpiry?: {since: number, timer: Timeout}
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

  private clearDraft() {
    if (this.draftExpiry) clearTimeout(this.draftExpiry.timer)
    this.draftExpiry = undefined
    this.secret.set('')
    this.password.set('')
    this.account.set('')
    this.appId.set('')
    this.alias.set('')
  }

  private reset() {
    this.pin.set('')
    this.clearDraft()
    session.hideSettings()
  }

  private phoneVisibility(visible: boolean) {
    if (!visible) {
      // Only unsubmitted fields may survive a brief trip to another app.
      // Session.changed still cancels probes and discards unconfirmed grants.
      this.pin.set('')
      if (this.draftExpiry || ![this.alias, this.appId, this.secret, this.account, this.password]
        .some(input => input.get().length > 0)) return
      const since = Date.now()
      const timer = setTimeout(() => {
        if (this.draftExpiry?.timer === timer) this.clearDraft()
      }, draftLifetime)
      this.draftExpiry = {since, timer}
      return
    }
    const expiry = this.draftExpiry
    if (!expiry) return
    // Android may suspend timers in the background. Check elapsed time on resume too.
    clearTimeout(expiry.timer)
    this.draftExpiry = undefined
    const away = Date.now() - expiry.since
    if (away < 0 || away >= draftLifetime) this.clearDraft()
  }

  private receipt() {
    const id = ++this.receiptRead
    void recentRemote().then(text => {
      if (this.receiptRead === id) this.recent.set(text)
    }).catch(() => {})
  }

  private detect(route: 'bluetooth' | 'network') {
    const form = {clientId:this.appId.get(), clientSecret:this.secret.get(), username:this.account.get(),
      password:this.password.get(), alias:this.alias.get()}
    this.reset()
    void session.detect(form, route)
  }

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      const busy = session.phase !== 'idle'
      const network = session.route === 'network'
      this.status.set(session.pathName + '    /    ' + (session.automatic ? '打开即开锁' : '语音口令'))
      this.triggerHint.set(session.automatic ? '当前打开即开锁，不收音。保存语音口令后将切换为语音模式。' :
        '看到「正在听」后说「' + session.phrase + '」。最多收音 15 秒，按旋钮可取消。')
      const ready = session.startupHint
      this.title.set(ready ? (network ? '网络授权已保存' : '蓝牙钥匙已保存') : session.title)
      this.detail.set(ready ? (network ? '请在下方确认目标和触发方式' : '请在星河助手核对待命状态') : session.detail)
      this.busy.set(busy)
      this.notReady.set(busy || !session.usable || session.automatic || !session.deviceBuild)
      this.autoLabel.set(session.automatic ? '已启用打开即开锁' : '设置' + session.pathName + '打开即开锁')
      this.autoNote.set(network ? '即使在外地，误启动也可能远程开门。此方式不经过星河助手，没有蓝牙距离限制、助手通知或演练。' :
        '真实待命时，手机在门锁附近就可能开门。可先在星河助手开启演练。')
      const ble = session.bluetooth
      const target = ble ? '「' + ble.alias + '」 · 尾号 ' + ble.mac.replace(/:/g,'').slice(-4) : ''
      this.bleStatus.set(ble ? target + (ble.expiresAt > Date.now() ? '\n离线可用至 ' + keyTime(ble.expiresAt) :
        '\n缓存已到期，下次开锁需联网核验') : '尚未读取蓝牙钥匙。请登录通通锁并指定门锁。')
      this.blePair.set(session.paired ? '本机已配对。更新助手后无需重复配对。' :
        '请在星河助手 → 眼镜配对中生成配对码，90 秒内粘贴到下方。')
      this.rehearsalHint.set(network ? '当前仍是网络模式，打开眼镜应用可能真实开门。先保存蓝牙钥匙或点「切换到蓝牙语音」，确认顶部显示蓝牙后再演练。' :
        '已选蓝牙。请在星河助手 1.0 点「开始演练」，再从眼镜打开应用。演练通过后，在助手核对门锁并启用真实待命。')
      this.active.set(network ? (session.networkLabel ? '网络目标    ' + session.networkLabel : '网络授权待验证') :
        session.paired ? (ble ? '蓝牙   ' + target : '已配对 · 请设置蓝牙钥匙') : '请先配对星河助手')
      this.cannotSaveBle.set(busy || !session.bleTarget)
      this.noBle.set(busy || !ble || !session.deviceBuild)
      this.bleSave.set(session.bleTarget ? '保存「' + session.bleTarget + '」并使用蓝牙' : '加密保存并使用蓝牙')
      this.bleResult.set(session.bleTarget ? '已找到「' + session.bleTarget + '」。请在 90 秒内核对并保存。' :
        ready ? '查找钥匙不会开门。' : session.title + ' · ' + session.detail)
      this.cannotSave.set(busy || !session.canSave)
      this.cannotAck.set(busy || !session.pending)
      if (!busy && this.receiptRead > 0) this.receipt()
      this.noProbe.set(busy || !session.deviceBuild)
      this.verify.set(session.phase === 'probe' ? '正在检测' : '只读检测 · 不开锁')
      this.networkResult.set(session.previewLabel ? '已验证「' + session.previewLabel + '」，90 秒内可保存。' :
        ready || session.title === '请先配对手机' ? '检测不会开锁，也不会切换当前方式。' : session.title + ' · ' + session.detail)
      this.info.set(!session.deviceBuild ? '开发构建已停用开锁和账号验证，请使用设备版。' :
        session.pending ? '请到网络页核实上次结果。' : '切换连接方式后恢复语音口令。设置完成后，请退出再从眼镜主页打开。')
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
        routeLink('网络   ·   通通锁直连', '联网检测  ›', this.busy, () => this.nav.push('network')),
        Space(8), note(this.info), Space(20),
        heading('触发方式'), Space(8),
        note(this.triggerHint), Space(10),
        routeLink('语音口令', '编辑  ›', this.busy, () => this.nav.push('phrase')),
        Space(10), secondary(this.autoLabel,this.notReady,() => this.nav.push('auto')),
        Space(12), note('打开即开锁不收音。更换安装包、配对或重新授权后需重新开启。'),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private phraseEditor(): UI {
    // The phone IME can cover the lower half of the scene without resizing it.
    // Keep the draft scoped to this route and all actions above the keyboard.
    const draft = state(session.phrase)
    const hint = state('输入 2–12 个汉字或英文字母，可含数字，不含标点和空格。')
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
        Space(20), heading('配对助手'), Space(8), note(this.blePair),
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

  private credentials(): UI {
    return Column({}, [
      Space(12), field(this.alias,'通通锁中的完整锁别名',false,this.busy),
      Space(8), field(this.appId,'国区应用 clientId',true,this.busy),
      Space(8), field(this.secret,'同一应用 clientSecret',true,this.busy),
      Space(8), field(this.account,'手机号或邮箱',true,this.busy),
      Space(8), field(this.password,'通通锁 App 登录密码',true,this.busy),
    ]).style({width:full})
  }

  private bleKey(): UI {
    return Scroll({}, [
      Column({}, [
        secondary('返回蓝牙设置',this.busy,() => this.nav.pop()), Space(18),
        heading('选择蓝牙门锁'), Space(8),
        note('先断开调试和抓包。填入通通锁中的完整别名，只查找这把锁的限期授权管理员钥匙。无需网关或远程开锁权限。'),
        Space(6), note('可切屏复制，每次请在 2 分钟内返回。请用通通锁账号登录，不要填门锁密码。'),
        this.credentials(),
        Space(12), primary('查找电子钥匙 · 不开锁',this.noProbe,() => this.detect('bluetooth')),
        Space(10), Text({str:this.bleResult}).style({width:full,fontSize:16,textColor:ink}),
        Space(12), note('保存会替换本机原蓝牙钥匙并恢复语音模式。密码、应用密钥和刷新令牌不保存。'),
        Space(8), note('雷鸟本地加密保存电子钥匙和访问令牌。密钥文件与密文在同一应用内，完整数据泄露可能影响其他锁。'),
        Space(12), primary(this.bleSave,this.cannotSaveBle,() => { void session.useBluetooth(true) }),
        Space(10), secondary('清空输入',this.busy,() => this.reset()),
        Space(16), heading('离线使用'), Space(8),
        note('最多缓存 24 小时。上次核验满 4 小时后，使用时尝试联网更新。离线期间无法即时得知撤权。令牌到期需重新登录。'),
        Space(8), note('提交会清空输入。切屏或退出本页会取消查找，清除未保存的结果。'),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }

  private network(): UI {
    this.receipt()
    return Scroll({}, [
      Column({}, [
        secondary('返回设置',this.busy,() => this.nav.pop()), Space(18),
        heading('门锁联网检测'), Space(8),
        note('先断开调试和抓包。登录通通锁后，只读查询门锁电量，检查网关或 Wi-Fi 连接。请勿输入门锁密码。'),
        Space(6), note('可切到其他应用复制。每次请在 2 分钟内返回，输入只留在内存中。'),
        this.credentials(),
        Space(12), primary(this.verify,this.noProbe,() => this.detect('network')),
        Space(10), Text({str:this.networkResult}).style({width:full,fontSize:16,textColor:ink}),
        Space(10), secondary('清空输入',this.busy,() => this.clearDraft()),
        Space(10), note('提交检测会清空输入。通过后 90 秒内可选择保存。切屏会取消进行中的检测并清除未保存的检测结果。'),
        Space(18), heading('保存到本机'), Space(6),
        note('加密保存访问令牌、应用编号和目标信息。密码、应用密钥和刷新令牌不保存。令牌到期后需重新登录。'),
        Space(8), note('密钥文件与密文都在雷鸟应用沙箱中。完整沙箱泄露可能影响账号下其他锁。保存后将使用真实网络开锁。'),
        Space(12), primary('加密保存并切换到网络语音',this.cannotSave,() => { void session.useNetwork(true) }),
        Space(20), heading('管理网络开锁'), Space(6),
        note('网络方式无需星河助手，助手的演练和停止待命对它无效。'),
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
        Space(12), note('眼镜页面启动后会直接提交一次。系统无法确认是否由你按下旋钮，重启也可能触发。请断开开发连接。自动上锁无法关上已被推开的门。'),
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
