import { appContext, Button, Color, Column, Dimension, Row, Scroll, Space, state, Text, TextField, UIScene, type Timeout, type UI } from 'rapp'
import { session } from './session'

const full = Dimension.percent(1)
const green = 0x44ff66
const ink = 0x10283b
const mint = 0x8cf5d5
const muted = 0x466071

export class GlassesScene extends UIScene {
  private readonly summary = state('')
  private readonly title = state('')
  private readonly detail = state('')
  private readonly action = state('')
  private readonly disabled = state(false)

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      this.summary.set('星河电量    ·    ' + (!session.paired ? '待配对' :
        session.phase === 'speech' ? '眼镜收音' : '只读查询'))
      this.title.set(session.title)
      this.detail.set(session.detail)
      this.action.set(session.phase === 'speech' ? '取消收音' :
        session.phase === 'reading' ? '停止等待' : session.paired ? '再听一次' : '等待手机配对')
      this.disabled.set(!session.paired || session.phase === 'pair' || session.phase === 'forget')
    }))
    this.container.registerSceneCleanup(() => session.stopGlasses())
    try {
      this.container.registerSceneCleanup(appContext.onSceneVisibilityChanged(({target, visible}) => {
        if (target === 'glasses') session.visible(visible)
      }))
      if (appContext.isSceneVisible('glasses')) session.visible(true)
    } catch { /* Manual retry remains available if the host lacks visibility events. */ }
  }

  protected override buildContent(): UI {
    return Column({align:'center', justify:'center'}, [
      Text({str:this.summary, gravity:'center', maxLines:1})
        .style({width:full,height:30,fontSize:20,textColor:green}),
      Space(8),
      Text({str:this.title, gravity:'center', maxLines:1})
        .style({width:full,height:48,fontSize:32,textColor:green}),
      Text({str:this.detail, gravity:'center', maxLines:1})
        .style({width:full,height:34,fontSize:21,textColor:green}),
      Space(14),
      Button({label:this.action,disabled:this.disabled}).design({kind:'secondary'})
        .style({width:190,height:46,fontSize:20,textColor:green,focusable:true,borderRadius:10,
          background:{normal:0x000000,focused:Color.argb(0x6644ff66),disabled:0x000000}})
        .onClick(() => session.voice()),
    ]).style({width:full,height:full,padding:{left:10,right:10,top:6,bottom:6},background:0x000000})
  }
}

export class PhoneScene extends UIScene {
  private readonly status = state('')
  private readonly title = state('')
  private readonly detail = state('')
  private readonly busy = state(false)
  private readonly pin = state('')
  private readonly action = state('')
  private readonly cannotForget = state(true)
  private readonly forgetLabel = state('解除本机配对')
  private confirmUntil = 0
  private confirmTimer?: Timeout

  private dismissConfirmation() {
    if (this.confirmTimer !== undefined) clearTimeout(this.confirmTimer)
    this.confirmTimer = undefined
    this.confirmUntil = 0
    this.forgetLabel.set('解除本机配对')
  }

  private reset() {
    this.pin.set('')
    this.dismissConfirmation()
  }

  private submit() {
    const pin = this.pin.get()
    this.reset()
    session.pairPhone(pin)
  }

  private forget() {
    if (!session.paired || this.busy.get()) return
    const left = this.confirmUntil - Date.now()
    this.reset()
    if (left > 0 && left <= 5000) void session.unpair()
    else {
      this.confirmUntil = Date.now() + 5000
      this.forgetLabel.set('5 秒内再点一次确认解除')
      this.confirmTimer = setTimeout(() => this.dismissConfirmation(), 5000)
    }
  }

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      this.status.set(session.paired ? '本机已配对' : '等待配对')
      this.title.set(session.title)
      this.detail.set(session.detail)
      this.action.set(session.phase === 'pair' ? '正在验证' : session.paired ? '使用新码重新配对' : '确认配对')
      this.busy.set(session.phase !== 'idle')
      this.cannotForget.set(!session.paired || this.busy.get())
      if (this.cannotForget.get()) this.dismissConfirmation()
    }))
    this.container.registerSceneCleanup(() => this.reset())
    try {
      this.container.registerSceneCleanup(appContext.onSceneVisibilityChanged(({target, visible}) => {
        if (target === 'phone' && !visible) this.reset()
      }))
    } catch { /* The code is also cleared on submit and scene cleanup. */ }
  }

  protected override buildContent(): UI {
    return Scroll({}, [
      Column({}, [
        Row({align:'center',justify:'between'}, [
          Text({str:'星河电量'}).style({fontSize:25,textColor:ink}),
          Text({str:this.status}).style({fontSize:14,textColor:muted}),
        ]).style({width:full,height:40}),
        Space(14),
        Column({}, [
          Text({str:'门锁电量   /   只读'}).style({width:full,fontSize:14,textColor:mint}),
          Space(10),
          Text({str:this.title}).style({width:full,fontSize:22,textColor:0xffffff}),
          Space(8),
          Text({str:this.detail}).style({width:full,fontSize:15,textColor:mint}),
        ]).style({width:full,padding:20,background:ink,borderRadius:20}),
        Space(20),
        Text({str:'手机配对'}).style({fontSize:18,textColor:ink}),
        Space(6),
        Text({str:'在「星河配对」点「生成配对码」。保持手机解锁，90 秒内切回雷鸟，在这里输入一次性配对码。'})
          .style({width:full,fontSize:15,textColor:muted}),
        Space(10),
        TextField({bind:this.pin,placeholder:'12 位数字配对码',keyboardType:'number',imeAction:'done',
          obscureText:true,maxLength:12,autoCorrect:false,softKeyboard:'auto',readOnly:this.busy})
          .onEvent('textChange', () => this.dismissConfirmation())
          .style({width:full,height:50,fontSize:18,textColor:ink,padding:12,background:0xffffff,borderRadius:12}),
        Space(10),
        Button({label:this.action,disabled:this.busy}).design({kind:'primary'})
          .style({width:full,height:48,fontSize:17,borderRadius:14,textColor:0xffffff,
            background:{normal:0x096959,focused:0x074f43,disabled:0x809791}})
          .onClick(() => this.submit()),
        Space(20),
        Text({str:'用眼镜查询'}).style({fontSize:18,textColor:ink}),
        Space(6),
        Text({str:'配对后，在「星河助手」点「开启待命」。首次使用请亮屏授权麦克风。用旋钮打开「星河电量」，看到正在听后说「查询门锁电量」。'})
          .style({width:full,fontSize:15,textColor:muted}),
        Space(8),
        Text({str:'每次打开最多收音 15 秒。按旋钮可取消或重听。广播参考值可能与蓝牙实测不同。'})
          .style({width:full,fontSize:15,textColor:muted}),
        Space(18),
        Button({label:this.forgetLabel,disabled:this.cannotForget}).design({kind:'secondary'})
          .style({width:full,height:44,fontSize:16,borderRadius:14,textColor:ink,
            background:{normal:0xdbece6,focused:0xc8e6df,disabled:0xe2e8ed}})
          .onClick(() => this.forget()),
        Space(8),
        Text({str:'这里只清除雷鸟端的配对记录。要撤销手机授权，请同时在「星河配对」解除。'})
          .style({width:full,fontSize:13,textColor:muted}),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }
}
