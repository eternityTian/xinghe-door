import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'

// Exercise the packed app, including its decorators, without a device or audio input.
const code = readFileSync(new URL('../build/intermediate/main.js', import.meta.url), 'utf8')
const read = value => value?.get ? value.get() : value

function mockSpeech() {
  const states = new Set(), errors = new Set()
  function listen(set, fn) { set.add(fn); return () => set.delete(fn) }
  const speech = {
    caps: { available: true, sources: ['phone', 'glasses'], defaultSource: 'phone', streaming: false, maxDurationMs: 20000 },
    starts: [], finishes: [], cancels: [], probes: 0,
    text: '打卡',
    get listeners() { return states.size + errors.size },
    async capabilities() { speech.probes++; return speech.caps },
    onState: fn => listen(states, fn),
    onError: fn => listen(errors, fn),
    emit(sessionId, state) {
      for (const fn of [...states]) fn({ sessionId, source: 'glasses', state })
    },
    fail(sessionId, code) {
      for (const fn of [...errors]) fn({ sessionId, code, message: code })
    },
    async start(options) {
      const sessionId = 's' + (speech.starts.length + 1)
      speech.starts.push({ ...options })
      const session = { sessionId, source: options.source, state: 'recording' }
      return speech.onStart ? speech.onStart(session) : session
    },
    async finish(sessionId) {
      speech.finishes.push(sessionId)
      const final = { sessionId, source: speech.starts.at(-1).source, state: 'completed', text: speech.text }
      return speech.onFinish ? speech.onFinish(final) : final
    },
    async cancel(sessionId) {
      speech.cancels.push(sessionId)
      return { sessionId, source: 'glasses', state: 'cancelled' }
    },
  }
  return speech
}

async function launch({
  disk = new Map(), failRegistration = false, failWrite = false, noPhone = false,
  visible = false, waiting = false, configure = () => {},
} = {}) {
  const scenes = {}, cleanups = {}, timers = new Map()
  const speech = mockSpeech()
  configure(speech)
  const displayed = { glasses: visible, phone: !noPhone }
  const observers = new Set()
  function visibility(change) {
    displayed[change.target] = change.visible
    for (const notify of [...observers]) notify(change)
  }
  let target, tools, timerId = 0
  const errors = []
  const rapp = {
    speechRecognition: speech,
    UIScene: class {
      container = { registerSceneCleanup(fn) { cleanups[target].push(fn) } }
      setFocusWrapEnabled() {}
    },
    Dimension: { percent: x => x },
    Color: { argb: x => x },
    state(value) { return { get: () => value, set: x => { value = x } } },
    Space() {},
    Text: 'text', Button: 'button', Row: 'row', Scroll: 'scroll', Column: 'column',
    withUIConfigure(kind, [props, children], configure) {
      const node = {
        kind, props,
        style(style) { this.styles = style; return this },
        design() { return this },
        onClick(fn) { this.click = fn; return this },
      }
      scenes[target].push(node)
      configure?.(node)
      children?.()
      return node
    },
    storage: {
      async get(key) { return disk.get(key) ?? null },
      async set(key, data) {
        if (failWrite) throw Error('disk full')
        disk.set(key, structuredClone(data))
      },
    },
    appContext: {
      isSceneVisible(side) { return displayed[side] },
      onSceneVisibilityChanged(fn) { observers.add(fn); return () => observers.delete(fn) },
      async runScene(Scene, { on }) {
        if (on === 'phone' && noPhone) throw Error('no phone scene')
        target = on
        scenes[on] = []
        cleanups[on] = []
        const instance = new Scene()
        instance.onCreate()
        instance.buildContent()
      },
      async provideAppFunction(instance) {
        if (failRegistration) throw Error('not supported')
        tools = instance
        return { functions: instance.constructor.__appFunction.tools }
      },
    },
    reportCrash(e) { errors.push(e) },
  }
  // Hold timers entirely in the sandbox. No sleeping or live Node timers.
  let now = Date.UTC(2026, 0, 2, 7)
  class VirtualDate extends Date {
    constructor(...args) { super(...(args.length ? args : [now])) }
    static now() { return now }
  }
  rapp.timers = {
    setTimeout(fn, ms = 0, ...args) {
      timers.set(++timerId, { ms, at: now + Math.max(0, ms), run: () => fn(...args) })
      return timerId
    },
    clearTimeout(id) { timers.delete(id) },
  }
  runInNewContext(code, {rapp, ...rapp.timers, Date: VirtualDate, __appRuntimeMeta: {argv: []}})
  async function settle() {
    await setImmediate()
    assert.deepEqual(errors, [])
  }
  const earliest = () => [...timers].sort((a,b) => a[1].at - b[1].at)[0]
  async function advance(ms) {
    const end = now + ms
    await settle()
    for (let fired = 0; ; fired++) {
      const entry = earliest()
      if (!entry || entry[1].at > end) break
      assert.ok(fired < 1000, 'timer did not advance')
      timers.delete(entry[0])
      now = entry[1].at
      entry[1].run()
      await settle()
    }
    now = end
    await settle()
  }
  await settle()
  // Existing A/B tests run after the one-shot automatic start window has closed.
  if (!visible && !waiting) {
    await advance(10001)
    visibility({target:'glasses', visible:true})
    await settle()
  }
  function text(side) {
    return scenes[side].filter(x => x.kind === 'text').map(x => read(x.props.str)).join('\n')
  }
  async function click(side, index) {
    const buttons = scenes[side].filter(x => x.kind === 'button')
    assert.equal(buttons.length, 2)
    const button = buttons[index]
    assert.ok(!read(button.props.disabled) && !read(button.styles?.disabled), 'disabled: ' + read(button.props.label))
    button.click()
    // Do not await the handler; start/finish can stay pending across button clicks.
    await settle()
  }
  return {
    tools, speech, text, settle, timers, visibility, advance,
    mic: () => click('glasses', 0),
    changeSource: () => click('phone', 1),
    next: (side = 'glasses') => click(side, side === 'glasses' ? 1 : 0),
    async close() {
      for (const group of Object.values(cleanups)) for (const off of group.splice(0)) off()
      await settle()
    },
    async expire() {
      const entry = earliest()
      assert.ok(entry, 'expected a pending timeout')
      await advance(entry[1].at - now)
    },
    counts(a, b, c = 0) {
      const screen = text('glasses').replace(/\s+/g, '')
      assert.ok(screen.includes('A调用' + a + '次'), screen)
      assert.ok(screen.includes('B打卡' + b + '次'), screen)
      assert.ok(screen.includes('C打卡' + c + '次'), screen)
    },
  }
}

test('星河测试 shows its launch number on both screens and stays quiet after the launch window', async () => {
  const disk = new Map()
  for (const n of [1, 2]) {
    const app = await launch({disk})
    for (const side of ['glasses', 'phone']) {
      assert.match(app.text(side), /星河测试/)
      assert.ok(app.text(side).includes('启动 #' + n))
    }
    app.visibility({target:'glasses', visible:false})
    app.visibility({target:'glasses', visible:true})
    await app.settle()
    assert.equal(app.speech.starts.length, 0)
    assert.ok(app.text('glasses').includes('启动 #' + n))
    app.counts(0, 0)
    await app.close()
  }
})

test('A registers its tool, runs only on invocation, and resets from either screen', async () => {
  const app = await launch()
  const tools = app.tools.constructor.__appFunction.tools
  assert.equal(tools.length, 1)
  assert.equal(tools[0].name, 'voice_test_check_in')
  assert.match(tools[0].description, /小雷小雷，执行星河打卡/)
  assert.doesNotMatch(tools[0].description, /语音测试打卡/)
  assert.match(app.text('phone'), /小雷小雷，执行星河打卡/)
  assert.match(app.text('glasses'), /已注册/)
  app.visibility({target:'phone', visible:false})
  app.counts(0, 0)
  const first = app.tools.voice_test_check_in()
  assert.equal(first.count, 1)
  assert.equal(first.message, '星河打卡成功，本轮 1 次')
  assert.equal(app.tools.voice_test_check_in().count, 2)
  app.counts(2, 0)
  assert.match(app.text('phone'), /第 1 轮 · 调用 2 次/)
  await app.next()
  app.counts(0, 0)
  assert.match(app.text('phone'), /眼镜 · 开始第 2 轮/)
  assert.equal(app.tools.voice_test_check_in().count, 1)
  await app.next('phone')
  assert.match(app.text('glasses'), /第\s*3\s*轮/)
  app.counts(0, 0)
  assert.equal(app.speech.starts.length, 0)
})

test('restart preserves recent history but starts with zero new invocations', async () => {
  const disk = new Map()
  const app = await launch({disk})
  for (let i=0; i<15; i++) app.tools.voice_test_check_in()
  await app.settle()
  assert.equal([...disk.values()][0].history.length, 12)
  const again = await launch({disk})
  assert.match(again.text('phone'), /启动 #2/)
  assert.match(again.text('phone'), /调用 15 次/)
  again.counts(0, 0)
})

test('unsupported A and storage failure are visible, B still works', async () => {
  const app = await launch({failRegistration: true, failWrite: true})
  assert.match(app.text('glasses'), /注册失败/)
  assert.match(app.text('phone'), /存储不可用/)
  await app.mic()
  await app.mic()
  app.counts(0, 1)
})

test('glasses work without a phone scene', async () => {
  const app = await launch({noPhone:true})
  app.tools.voice_test_check_in()
  app.counts(1, 0)
})

test('B records only on command, selects glasses explicitly, and counts separately from A', async () => {
  const app = await launch()
  const { speech } = app
  const baseline = speech.probes
  assert.equal(speech.starts.length, 0)
  app.tools.voice_test_check_in()
  speech.text = ' 打 卡！。 '
  await app.mic()
  assert.equal(speech.probes, baseline + 1)
  assert.deepEqual(speech.starts, [{source:'glasses', language:'zh-CN'}])
  app.counts(1, 0)
  await app.mic()
  assert.deepEqual(speech.finishes, ['s1'])
  app.counts(1, 1)
  speech.emit('s1', 'completed')
  await app.settle()
  app.counts(1, 1)
  assert.equal(app.tools.voice_test_check_in().count, 2)
  app.counts(2, 1)
  await app.next('phone')
  app.counts(0, 0)
})

test('B ends a recording automatically even without a second press or streaming events', async () => {
  const app = await launch()
  await app.mic()
  assert.ok([...app.timers.values()].some(({ms}) => ms > 0 && ms <= 5000))
  await app.expire()
  assert.deepEqual(app.speech.finishes, ['s1'])
  app.counts(0, 1)
})

test('B ignores empty, partial, negated and longer phrases without saving transcripts', async () => {
  const disk = new Map()
  const app = await launch({disk})
  for (const text of [' ！', '打', '不要打卡', '执行星河打卡', '小雷小雷，执行星河打卡', '打卡打卡', '这是不应存储的测试短句']) {
    app.speech.text = text
    await app.mic()
    await app.mic()
    app.counts(0, 0)
  }
  assert.equal(app.speech.finishes.length, 7)
  assert.doesNotMatch(JSON.stringify([...disk.values()]), /这是不应存储的测试短句/)
})

test('B buffers completion before start resolves, ignores other sessions and finishes once', async () => {
  const app = await launch()
  const { speech } = app
  speech.onStart = session => {
    speech.fail('old', 'ASR_NO_SPEECH')
    speech.emit('old', 'completed')
    speech.emit(session.sessionId, 'completed')
    return session
  }
  await app.mic()
  speech.emit('s1', 'completed')
  await app.settle()
  assert.deepEqual(speech.finishes, ['s1'])
  app.counts(0, 1)
})

test('B waits for recording before starting the host-limited capture timer', async () => {
  const app = await launch()
  app.speech.caps.maxDurationMs = 1500
  app.speech.onStart = session => ({...session, state:'starting'})
  await app.mic()
  assert.equal(app.speech.finishes.length, 0)
  app.speech.emit('s1', 'recording')
  await app.settle()
  assert.ok([...app.timers.values()].some(({ms}) => ms > 0 && ms <= 1500))
  await app.expire()
  app.counts(0, 1)
})

test('B rejects a valid phrase from a mismatched, phone or cancelled final', async () => {
  const app = await launch()
  for (const override of [{sessionId:'old'}, {source:'phone'}, {state:'cancelled'}]) {
    app.speech.onFinish = final => ({...final, ...override})
    await app.mic()
    await app.mic()
    app.counts(0, 0)
  }
  assert.deepEqual(app.speech.finishes, ['s1','s2','s3'])
})

test('B never starts when unavailable or silently falls back to a phone microphone', async () => {
  const app = await launch()
  const { speech } = app
  speech.caps.available = false
  await app.mic()
  speech.caps.available = true
  speech.caps.sources = ['phone']
  await app.mic()
  assert.equal(speech.starts.length, 0)
  speech.caps.sources.push('glasses')
  speech.onStart = session => ({...session, source: 'phone'})
  await app.mic()
  assert.deepEqual(speech.cancels, ['s1'])
  assert.equal(speech.finishes.length, 0)
  app.counts(0, 0)
})

test('permission denial, host error and empty speech all restore a retryable B button', async () => {
  const app = await launch()
  const { speech } = app
  speech.onStart = () => { throw Object.assign(Error('permission denied'), {code:'PERMISSION_DENIED'}) }
  await app.mic()
  app.counts(0, 0)
  speech.onStart = undefined
  await app.mic()
  speech.fail('s2', 'ASR_UNCONFIGURED')
  await app.settle()
  speech.onFinish = () => { throw Object.assign(Error('no speech'), {code:'ASR_NO_SPEECH'}) }
  await app.mic()
  await app.mic()
  app.counts(0, 0)
  speech.onFinish = undefined
  await app.mic()
  await app.mic()
  assert.equal(speech.starts.length, 4)
  assert.deepEqual(speech.finishes, ['s3', 's4'])
  app.counts(0, 1)
})

test('phone cancels a delayed start, new recording ignores stale completion and error', async () => {
  const app = await launch()
  const { speech } = app
  const pending = Promise.withResolvers()
  speech.onStart = () => pending.promise
  await app.mic()
  await app.next('phone')
  pending.resolve({sessionId:'s1', source:'glasses', state:'recording'})
  await app.settle()
  assert.deepEqual(speech.cancels, ['s1'])
  speech.onStart = undefined
  await app.mic()
  speech.emit('s1', 'completed')
  speech.fail('s1', 'BUSY')
  await app.settle()
  app.counts(0, 0)
  await app.mic()
  assert.deepEqual(speech.finishes, ['s2'])
  assert.match(app.text('glasses'), /第\s*1\s*轮/)
  app.counts(0, 1)
})

test('glasses cancel pending recognition, late final cannot increment the new round', async () => {
  const app = await launch()
  const pending = Promise.withResolvers()
  app.speech.onFinish = () => pending.promise
  await app.mic()
  await app.mic()
  await app.next()
  await app.next()
  assert.match(app.text('glasses'), /第\s*2\s*轮/)
  pending.resolve({sessionId:'s1', source:'glasses', state:'completed', text:'打卡'})
  await app.settle()
  app.counts(0, 0)
})

test('B timeout stops a hung attempt and allows retry, no stale result counted', async () => {
  const app = await launch()
  const pending = Promise.withResolvers()
  app.speech.onFinish = () => pending.promise
  await app.mic()
  await app.mic()
  await app.expire()
  pending.resolve({sessionId:'s1', source:'glasses', state:'completed', text:'打卡'})
  await app.settle()
  app.counts(0, 0)
  app.speech.onFinish = undefined
  await app.mic()
  await app.mic()
  app.counts(0, 1)
})

test('scene cleanup cancels recording and releases all host listeners and timers', async () => {
  const app = await launch()
  await app.mic()
  assert.ok(app.speech.listeners >= 2)
  await app.close()
  assert.ok(app.speech.cancels.includes('s1'))
  assert.equal(app.speech.listeners, 0)
  assert.equal(app.timers.size, 0)
  app.speech.emit('s1', 'completed')
  await app.settle()
  assert.equal(app.speech.finishes.length, 0)
})

test('a screen waking after the 10s window rechecks capability without starting C', async () => {
  const app = await launch({waiting:true})
  await app.advance(10001)
  app.speech.caps.sources = ['phone']
  app.visibility({target:'glasses', visible:true})
  await app.settle()
  assert.match(app.text('phone'), /未列出眼镜麦克风/)
  await app.mic()
  assert.equal(app.speech.starts.length, 0)
  app.visibility({target:'glasses', visible:false})
  app.speech.caps.sources.push('glasses')
  app.visibility({target:'glasses', visible:true})
  await app.settle()
  assert.equal(app.speech.starts.length, 0)
  assert.match(app.text('glasses'), /眼镜语音可用/)
})

test('only explicit source selection enables a separate phone-mic round, still triggered by glasses', async () => {
  const app = await launch()
  app.speech.caps.sources = ['phone']
  await app.mic()
  await app.changeSource()
  assert.match(app.text('glasses'), /第 2 轮/)
  assert.match(app.text('glasses'), /手机收音/)
  assert.equal(app.speech.starts.length, 0)
  await app.mic()
  await app.mic()
  assert.deepEqual(app.speech.starts, [{source:'phone', language:'zh-CN'}])
  app.counts(0,1)
  assert.match(app.text('phone'), /手机收音 · 打卡 1 次/)
  await app.changeSource()
  app.counts(0,0)
  await app.mic()
  assert.equal(app.speech.starts.length, 1)
})

test('C records once per launch, counts down from 15, and tolerates phone hiding', async () => {
  const disk = new Map()
  for (const n of [1, 2]) {
    const app = await launch({disk, visible:true})
    assert.deepEqual(app.speech.starts, [{source:'glasses', language:'zh-CN'}])
    assert.ok(app.text('glasses').includes('启动 #' + n))
    app.counts(0, 0, 0)
    assert.match(app.text('glasses'), /15\s*秒/)
    app.visibility({target:'phone', visible:false})
    await app.advance(1000)
    assert.match(app.text('glasses'), /14\s*秒/)
    await app.advance(13999)
    assert.equal(app.speech.finishes.length, 0)
    app.speech.text = ' 打 卡！'
    await app.advance(1)
    assert.deepEqual(app.speech.finishes, ['s1'])
    assert.deepEqual(app.speech.cancels, [])
    app.counts(0, 0, 1)
    app.visibility({target:'glasses', visible:false})
    app.visibility({target:'glasses', visible:true})
    await app.advance(16000)
    assert.equal(app.speech.starts.length, 1)
    app.counts(0, 0, 1)
    await app.close()
    assert.equal(app.timers.size, 0)
  }
})

test('C waits for the first glasses display, then respects the shorter host limit', async () => {
  const app = await launch({waiting:true})
  app.speech.caps.maxDurationMs = 3000
  app.visibility({target:'phone', visible:true})
  await app.advance(9500)
  assert.equal(app.speech.starts.length, 0)
  app.visibility({target:'glasses', visible:true})
  await app.advance(2999)
  assert.equal(app.speech.starts.length, 1)
  assert.equal(app.speech.finishes.length, 0)
  await app.advance(1)
  app.counts(0, 0, 1)
})

test('C allows early finish. A, manual B and C increment separately and reset together', async () => {
  const app = await launch({visible:true})
  await app.mic()
  assert.deepEqual(app.speech.finishes, ['s1'])
  app.counts(0, 0, 1)
  assert.equal(app.tools.voice_test_check_in().count, 1)
  app.counts(1, 0, 1)
  await app.mic()
  await app.advance(4999)
  app.counts(1, 0, 1)
  await app.advance(1)
  app.counts(1, 1, 1)
  await app.next()
  app.counts(0, 0, 0)
  assert.match(app.text('glasses'), /第\s*2\s*轮/)
  await app.advance(15000)
  assert.equal(app.speech.starts.length, 2)
})

test('C ignores mismatches, does not retain transcripts, and never rearms on wake', async () => {
  const disk = new Map()
  const app = await launch({visible:true, disk})
  app.speech.text = '不要打卡，这是一段隐私测试内容'
  app.speech.emit('s1', 'completed')
  await app.settle()
  assert.deepEqual(app.speech.finishes, ['s1'])
  app.counts(0, 0)
  assert.doesNotMatch(JSON.stringify([...disk.values()]), /隐私测试内容/)
  app.visibility({target:'glasses', visible:false})
  app.visibility({target:'glasses', visible:true})
  await app.advance(20000)
  assert.equal(app.speech.starts.length, 1)
})

test('hiding glasses cancels C, ignores late host events and never restarts automatically', async () => {
  const app = await launch({visible:true})
  app.visibility({target:'glasses', visible:false})
  await app.settle()
  assert.deepEqual(app.speech.cancels, ['s1'])
  app.visibility({target:'glasses', visible:true})
  app.speech.emit('s1', 'completed')
  await app.advance(16000)
  assert.equal(app.speech.starts.length, 1)
  assert.equal(app.speech.finishes.length, 0)
  assert.equal(app.speech.listeners, 0)
  app.counts(0, 0)
})

test('C cancels a late start response when the glasses disappear during permission approval', async () => {
  const pending = Promise.withResolvers()
  const app = await launch({visible:true, configure(speech) {
    speech.onStart = () => pending.promise
  }})
  app.visibility({target:'glasses', visible:false})
  pending.resolve({sessionId:'s1', source:'glasses', state:'recording'})
  await app.advance(20000)
  assert.deepEqual(app.speech.cancels, ['s1'])
  assert.equal(app.speech.finishes.length, 0)
  app.counts(0, 0)
})

test('secondary button cancels C and an outstanding final cannot count for C or B', async () => {
  const app = await launch({visible:true})
  const pending = Promise.withResolvers()
  app.speech.onFinish = () => pending.promise
  await app.mic()
  assert.deepEqual(app.speech.finishes, ['s1'])
  await app.next()
  assert.deepEqual(app.speech.cancels, ['s1'])
  assert.match(app.text('glasses'), /第\s*1\s*轮/)
  app.speech.onFinish = undefined
  await app.mic()
  pending.resolve({sessionId:'s1', source:'glasses', state:'completed', text:'打卡'})
  await app.settle()
  app.counts(0, 0)
  await app.mic()
  app.counts(0, 1)
})

test('C never retries a denied start and manual B remains available', async () => {
  const app = await launch({visible:true, configure(speech) {
    speech.onStart = () => { throw Object.assign(Error('permission denied'), {code:'PERMISSION_DENIED'}) }
  }})
  app.visibility({target:'glasses', visible:false})
  app.visibility({target:'glasses', visible:true})
  await app.advance(1000)
  assert.equal(app.speech.starts.length, 1)
  app.counts(0, 0)
  app.speech.onStart = undefined
  await app.mic()
  await app.mic()
  app.counts(0, 1)
})

test('C rechecks a missing glasses source once without falling back to phone', async () => {
  const app = await launch({visible:true, configure(speech) {
    speech.caps.sources = ['phone']
  }})
  const initial = app.speech.probes
  assert.ok(initial > 0)
  await app.advance(500)
  assert.equal(app.speech.probes, initial + 1)
  await app.advance(15000)
  assert.equal(app.speech.probes, initial + 1)
  assert.equal(app.speech.starts.length, 0)
  app.counts(0, 0)
})

test('C may start on the second capability check if glasses just became ready', async () => {
  const app = await launch({visible:true, configure(speech) {
    speech.caps.sources = ['phone']
  }})
  await app.advance(499)
  assert.equal(app.speech.starts.length, 0)
  app.speech.caps.sources.push('glasses')
  await app.advance(1)
  assert.deepEqual(app.speech.starts, [{source:'glasses', language:'zh-CN'}])
  await app.mic()
  app.counts(0, 0, 1)
})

test('hiding glasses during the 500ms recheck prevents a delayed C recording', async () => {
  const app = await launch({visible:true, configure(speech) {
    speech.caps.sources = ['phone']
  }})
  app.visibility({target:'glasses', visible:false})
  app.speech.caps.sources.push('glasses')
  await app.advance(500)
  app.visibility({target:'glasses', visible:true})
  await app.advance(10000)
  assert.equal(app.speech.starts.length, 0)
})

for (const action of ['mic', 'changeSource', 'next']) {
  test('manual ' + action + ' disarms C before the first glasses display', async () => {
    const app = await launch({waiting:true})
    await app[action]()
    if (action === 'mic') {
      await app.mic()
      app.counts(0, 1)
    }
    app.visibility({target:'glasses', visible:true})
    await app.advance(16000)
    assert.equal(app.speech.starts.length, action === 'mic' ? 1 : 0)
    app.counts(0, action === 'mic' ? 1 : 0)
  })
}

test('C uses the time of an early recording event, not a delayed start response', async () => {
  const pending = Promise.withResolvers()
  const app = await launch({visible:true, configure(speech) {
    speech.onStart = session => {
      speech.emit(session.sessionId, 'recording')
      return pending.promise
    }
  }})
  await app.advance(3000)
  pending.resolve({sessionId:'s1', source:'glasses', state:'recording'})
  await app.advance(11999)
  assert.equal(app.speech.finishes.length, 0)
  await app.advance(1)
  assert.deepEqual(app.speech.finishes, ['s1'])
  app.counts(0, 0, 1)
})

test('C stays idle on unsupported hosts, including when the glasses reappear', async () => {
  const app = await launch({visible:true, configure(speech) {
    speech.caps.available = false
  }})
  await app.advance(500)
  app.visibility({target:'glasses', visible:false})
  app.speech.caps.available = true
  app.visibility({target:'glasses', visible:true})
  await app.advance(16000)
  assert.equal(app.speech.starts.length, 0)
  app.counts(0, 0, 0)
})
