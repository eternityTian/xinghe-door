import { appContext, Button, Color, Column, Dimension, Row, Scroll, Space, state, Text, UIScene, type UI } from 'rapp'
import { session } from './session'
import { cancelOrNext, checkSpeech, glassesVisibility, pressSpeech, stopSpeech, switchSource } from './speech'

const full = Dimension.percent(1)
const green = 0x44ff66
const appName = '星河测试'
const cue = '小雷小雷，执行星河打卡'

// Each scene owns its UI bindings. Only plain test data crosses the two targets.
export class GlassesScene extends UIScene {
  private readonly header = state('')
  private readonly count = state('')
  private readonly instruction = state('')
  private readonly detail = state('')
  private readonly hint = state('')
  private readonly action = state('')
  private readonly secondary = state('')

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      const { phase, bCount, cCount, count, round, registration, speechStatus, availability } = session
      this.header.set(appName + '  ·  启动 #' + session.launch + '  ·  第 ' + round + ' 轮  ·  A ' + registration)
      this.count.set('C 打卡 ' + cCount + ' 次   ·   B 打卡 ' + bCount + ' 次   ·   A 调用 ' + count + ' 次')
      this.instruction.set(phase === 'idle' ? '当前未收音  ·  可按键重试' :
        phase === 'processing' ? '收音已结束' :
        session.mode === 'C' ? 'C   启动自动收音' : 'B   按键收音')
      this.detail.set(speechStatus || availability)
      this.hint.set(phase === 'listening' ? '说完可提前结束，或等待自动识别' :
        phase === 'starting' ? '看到「正在听」再说话' :
        phase === 'processing' ? '本次使用' + session.micName + '麦克风' :
        session.mic === 'phone' ? '手机收音对照 · 按下旋钮后说「打卡」' : '选「B 开始」按下旋钮，再说「打卡」')
      this.action.set(phase === 'listening' ? '结束并识别' :
        phase === 'starting' ? '启动中' : phase === 'processing' ? '识别中' : 'B 开始')
      this.secondary.set(phase === 'idle' ? '下一轮' : '取消')
    }))
    this.container.registerSceneCleanup(stopSpeech)
    try {
      this.container.registerSceneCleanup(appContext.onSceneVisibilityChanged(({target, visible}) => {
        // The host supplies no reason for visibility changes. Never infer screen lock.
        session.visibility(target, visible)
        if (target === 'glasses') glassesVisibility(visible)
      }))
      session.glassesVisible = appContext.isSceneVisible('glasses')
      if (session.glassesVisible) glassesVisibility(true)
      else void checkSpeech()
    } catch {
      console.warn('[VoiceTest] visibility unavailable')
      void checkSpeech()
    }
  }

  protected override buildContent(): UI {
    return Column({ align: 'center', justify: 'center' }, [
      Text({ str: this.header, gravity: 'center', maxLines: 1 })
        .style({ width: full, height: 28, fontSize: 20, textColor: green }),
      Text({ str: this.count, gravity: 'center', maxLines: 1 })
        .style({ width: full, height: 30, fontSize: 21, textColor: green }),
      Text({ str: this.instruction, gravity: 'center', maxLines: 1 })
        .style({ width: full, height: 30, fontSize: 21, textColor: green }),
      Text({ str: this.detail, gravity: 'center', maxLines: 1 })
        .style({ width: full, height: 38, fontSize: 26, textColor: green }),
      Text({ str: this.hint, gravity: 'center', maxLines: 1 })
        .style({ width: full, height: 26, fontSize: 20, textColor: green }),
      Space(6),
      Row({ align: 'center', justify: 'center' }, [
        Button({ label: this.action }).design({kind:'secondary'})
          .style({width: 216, height: 44, fontSize: 22, textColor: green, focusable: true,
            background: { normal: 0x000000, focused: Color.argb(0x6644ff66) }, borderRadius: 8 })
          .onClick(pressSpeech),
        Space(14),
        Button({ label: this.secondary }).design({kind:'secondary'})
          .style({width: 166, height: 44, fontSize: 22, textColor: green, focusable: true,
            background: { normal: 0x000000, focused: Color.argb(0x6644ff66) }, borderRadius: 8 })
          .onClick(() => cancelOrNext('眼镜')),
      ]).style({width: full, height: 44}),
    ]).style({ width: full, height: full, padding: {left: 16, right: 16, top: 8, bottom: 8}, background: 0x000000 })
  }
}

const ink = 0x101b2c
const muted = 0x536379
const mint = 0x69f1ca

export class PhoneScene extends UIScene {
  private readonly header = state('')
  private readonly count = state('')
  private readonly stamp = state('')
  private readonly tool = state('')
  private readonly history = state('')
  private readonly label = state('')
  private readonly secondary = state('')
  private readonly micTitle = state('')
  private readonly micOptions = state('')
  private readonly micButton = state('')
  private readonly busy = state(false)

  protected override onCreate() {
    this.container.registerSceneCleanup(session.subscribe(() => {
      this.header.set('第 ' + session.round + ' 轮   /   启动 #' + session.launch)
      this.count.set('C 打卡 ' + session.cCount + ' 次   ·   B 打卡 ' + session.bCount + ' 次')
      this.micTitle.set((session.mode === 'C' ? 'C   启动自动收音' : 'B   手动按键') + '   ·   ' + session.micName + '收音')
      const display = session.glassesVisible === undefined ? '' :
        session.glassesVisible ? '镜上页面已显示' : '镜上页面未显示'
      this.micOptions.set('可用麦克风  ' + session.sources + '   ·   ' + display)
      this.micButton.set(session.mic === 'phone' ? '切回眼镜收音并开新一轮' :
        session.hasPhoneMic ? '改用手机收音并开新一轮' : '重新检查麦克风')
      this.busy.set(session.phase !== 'idle')
      this.stamp.set(session.speechStatus || session.availability)
      this.tool.set('A   小雷调用 ' + session.count + ' 次   ·   ' + session.registration + (session.last ? '   ' + session.last : ''))
      this.secondary.set(session.phase === 'idle' ? '开始下一轮' : '取消本次识别')
      this.label.set(session.persistenceLabel)
      this.history.set(session.history.join('\n'))
    }))
  }

  protected override buildContent(): UI {
    return Scroll({}, [
      Column({}, [
        Row({align: 'center', justify: 'between'}, [
          Text({str:appName}).style({fontSize: 24, textColor: ink}),
          Text({str:this.header}).style({fontSize: 14, textColor: muted}),
        ]).style({width:full, height:38}),
        Space(16),
        Column({}, [
          Text({str:this.micTitle}).style({fontSize: 16, textColor: mint}),
          Space(4),
          Text({str:this.count}).style({fontSize: 23, textColor: 0xffffff, height: 40}),
          Text({str:this.stamp}).style({width:full, fontSize: 16, textColor: mint}),
          Space(6),
          Text({str:this.micOptions}).style({width:full, fontSize: 13, textColor: 0xc9d6df}),
        ]).style({width: full, padding: 18, background: ink, borderRadius: 18}),
        Space(14),
        Text({str:'用旋钮打开「星河测试」，看到「正在听」后说「打卡」。每次新启动自动收音一次，最长 15 秒。首次请在手机授权。'})
          .style({width:full, fontSize:16, textColor: ink}),
        Space(8),
        Text({str:'要再试一次，选「B 开始」手动收音 5 秒。要测锁屏自动收音，请退出应用，锁屏后从眼镜主页重新打开。'})
          .style({width:full, fontSize:15, textColor: muted}),
        Space(16),
        Button({label:this.secondary}).design({kind:'primary'})
          .style({width: full, height: 50, fontSize: 17, borderRadius: 14, textColor: 0xffffff,
            background:{normal:0x096959, focused:0x074f43}})
          .onClick(() => cancelOrNext('手机')),
        Space(8),
        Button({label:this.micButton, disabled:this.busy}).design({kind:'secondary'})
          .style({width:full, height:42, fontSize:15, borderRadius:12, textColor:0x07594e,
            background:{normal:0xe0eee9, focused:0xc7e8dc, disabled:0xe3e6e8}})
          .onClick(switchSource),
        Space(18),
        Text({str:this.tool}).style({width:full, fontSize: 17, textColor: ink}),
        Space(4),
        Text({str:cue}).style({width:full, fontSize: 15, textColor: muted}),
        Space(18),
        Text({str:this.label}).style({fontSize: 15, textColor: muted}),
        Space(8),
        Column({}, [
          Text({str:this.history}).style({width: full, fontSize: 15, textColor: ink}),
        ]).style({width: full, padding: 14, background: 0xffffff, borderRadius: 14}),
        Space(12),
        Text({str:'C 和 B 使用雷鸟语音服务，本应用不保存录音或识别原文。应用重新启动时可能自动收音。A 统计工具调用，无法区分文字与语音。'})
          .style({width:full, fontSize: 14, textColor: muted}),
      ]).style({width: full, padding: 20}),
    ]).style({width: full, height: full, background: 0xf2f5f7})
  }
}
