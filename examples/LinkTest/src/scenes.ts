import { appContext, Button, Color, Column, Dimension, Row, Scroll, Space, state, Text, UIScene, type UI } from 'rapp'
import { session } from './session'

const full = Dimension.percent(1)
const green = 0x44ff66
const ink = 0x101e32
const mint = 0x7af2d3
const muted = 0x51637b

export class GlassesScene extends UIScene {
  private readonly summary = state('')
  private readonly title = state('')
  private readonly detail = state('')
  private readonly action = state('')
  private readonly busy = state(false)

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      this.summary.set('星河通信    ·    ' + (session.phase === 'speech' ? '眼镜收音' :
        session.phase === 'reading' ? '蓝牙只读' : '电量查询'))
      this.title.set(session.title)
      this.detail.set(session.detail)
      this.action.set(session.phase === 'speech' ? '取消收音' :
        session.phase === 'reading' ? '等待回执' : '语音查电量')
      this.busy.set(session.phase !== 'idle')
    }))
    this.container.registerSceneCleanup(() => session.stopGlasses())
    try {
      this.container.registerSceneCleanup(appContext.onSceneVisibilityChanged(({target, visible}) => {
        if (target === 'glasses') session.visible(visible)
      }))
      if (appContext.isSceneVisible('glasses')) session.visible(true)
    } catch { console.warn('[LinkTest] 请手动启动收音') }
  }

  protected override buildContent(): UI {
    const buttonStyle = {width:144, height:46, fontSize:20, textColor:green, focusable:true,
      background:{normal:0x000000,focused:Color.argb(0x6644ff66)}, borderRadius:9}
    return Column({ align:'center', justify:'center' }, [
      Text({str:this.summary, gravity:'center', maxLines:1})
        .style({width:full, height:30, fontSize:20, textColor:green}),
      Space(8),
      Text({str:this.title, gravity:'center', maxLines:1})
        .style({width:full, height:48, fontSize:32, textColor:green}),
      Text({str:this.detail, gravity:'center', maxLines:1})
        .style({width:full, height:34, fontSize:21, textColor:green}),
      Space(14),
      Row({align:'center', justify:'center'}, [
        Button({label:this.action}).design({kind:'secondary'})
          .style({...buttonStyle,width:178}).onClick(() => session.voice(true)),
        Space(8),
        Button({label:'发送测试', disabled:this.busy}).design({kind:'secondary'})
          .style(buttonStyle).onClick(() => session.send('g')),
        Space(8),
        Button({label:'语音打卡', disabled:this.busy}).design({kind:'secondary'})
          .style(buttonStyle).onClick(() => session.voice()),
      ]).style({width:full, height:46}),
    ]).style({width:full,height:full,padding:{left:10,right:10,top:6,bottom:6},background:0x000000})
  }
}

export class PhoneScene extends UIScene {
  private readonly summary = state('')
  private readonly title = state('')
  private readonly detail = state('')
  private readonly history = state('')
  private readonly location = state('')
  private readonly busy = state(false)
  private readonly tag = state('')

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      this.summary.set('眼镜测试回执   ' + session.replies + ' / ' + session.attempts)
      this.tag.set(session.tag ? '本机编号    ' + session.tag : '首次连接    /    待配对')
      this.title.set(session.title)
      this.detail.set(session.detail)
      this.history.set(session.history.join('\n\n') || '还没有查询记录')
      this.location.set(session.saved ? '最近记录   /   本机' : '最近记录   /   仅本次')
      this.busy.set(session.phase !== 'idle')
    }))
  }

  protected override buildContent(): UI {
    return Scroll({}, [
      Column({}, [
        Row({align:'center', justify:'between'}, [
          Text({str:'星河通信'}).style({fontSize:25,textColor:ink}),
          Text({str:'门锁电量  /  只读'}).style({fontSize:14,textColor:muted}),
        ]).style({width:full,height:40}),
        Space(14),
        Column({}, [
          Text({str:this.tag}).style({width:full, fontSize:15, textColor:mint}),
          Space(8),
          Text({str:this.title}).style({width:full, fontSize:22, textColor:0xffffff}),
          Space(8),
          Text({str:this.detail}).style({width:full, fontSize:15, textColor:mint}),
        ]).style({width:full, padding:20, background:ink, borderRadius:20}),
        Space(18),
        Text({str:'首次配对'}).style({fontSize:17,textColor:ink}),
        Space(6),
        Text({str:'在「星河接收」点「开始接收」，再回这里点「配对手机」。回到接收端，核对两端的 8 位编号后确认。配对完成即可停止接收。'})
          .style({width:full,fontSize:15,textColor:muted}),
        Space(10),
        Button({label:'配对手机',disabled:this.busy}).design({kind:'primary'})
          .style({width:full,height:48,fontSize:17,borderRadius:14,textColor:0xffffff,
            background:{normal:0x096959,focused:0x074f43,disabled:0x809791}})
          .onClick(() => session.pairPhone()),
        Space(20),
        Text({str:'锁屏查询'}).style({fontSize:17,textColor:ink}),
        Space(6),
        Text({str:'首次请亮屏按眼镜上的「语音查电量」授权。测试前先退出眼镜应用，在「星河助手」接收单次钥匙并点「等待眼镜查询」。就绪后锁屏，到门旁用旋钮打开「星河通信」。'})
          .style({width:full,fontSize:15,textColor:muted}),
        Space(8),
        Text({str:'应用打开后自动收音最多 15 秒。看到正在听，只说「查询门锁电量」。如未听清，可在眼镜端再试。'})
          .style({width:full,fontSize:15,textColor:ink}),
        Space(20),
        Text({str:this.summary}).style({fontSize:15,textColor:muted}),
        Space(8),
        Button({label:'手机自检',disabled:this.busy}).design({kind:'secondary'})
          .style({width:full,height:44,fontSize:16,borderRadius:14,textColor:ink,
            background:{normal:0xdbece6,focused:0xc8e6df,disabled:0x809791}})
          .onClick(() => session.send('p')),
        Space(8),
        Text({str:'自检、发送测试和语音打卡沿用 5 分钟接收服务，均不读取门锁。'})
          .style({width:full,fontSize:13,textColor:muted}),
        Space(18),
        Text({str:this.location}).style({fontSize:16,textColor:ink}),
        Space(10),
        Column({}, [
          Text({str:this.history}).style({width:full,fontSize:14,textColor:ink}),
        ]).style({width:full,padding:16,background:0xffffff,borderRadius:16}),
      ]).style({width:full,padding:20}),
    ]).style({width:full,height:full,background:0xf1f5f8})
  }
}
