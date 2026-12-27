import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import ts from 'typescript'

const code = ts.transpileModule(readFileSync(new URL('../src/speech.ts', import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText
const recording = { sessionId: 'current', source: 'glasses', state: 'recording' }
const completed = { ...recording, state: 'completed', text: '开锁' }
const caps = { available: true, streaming: true, sources: ['phone','glasses'],
  defaultSource: 'phone', maxDurationMs: 30000 }

// No device, microphone, network or wall-clock delay. Retain copies of the
// host callbacks to model events already queued when a listener is removed.
async function simulate(options = {}) {
  let now = 1700000000000
  const callbacks = {}, active = new Set(), timers = new Map()
  const updates = [], results = [], starts = [], finishes = [], cancelled = [], logs = []
  const api = {}
  const subscribe = name => fn => {
    callbacks[name] = fn
    active.add(fn)
    return () => active.delete(fn)
  }
  const speechRecognition = {
    onState: subscribe('state'), onError: subscribe('error'), onResult: subscribe('result'),
    capabilities: async () => options.capabilities ?? { ...caps, ...options.caps },
    async start(config) {
      starts.push({...config})
      if (options.denied) throw Object.assign(Error('PRIVATE_ASR_DETAIL'), {code: 'PERMISSION_DENIED'})
      return options.start ?? recording
    },
    async finish(id) {
      finishes.push(id)
      return options.finish ?? completed
    },
    async cancel(id) { cancelled.push(id); return {state: 'cancelled'} },
  }
  function log(...args) { logs.push(args) }
  runInNewContext(code, {
    require(name) { assert.equal(name, 'rapp'); return {speechRecognition} },
    exports: api, Date: {now: () => now},
    console: {log, error:log, warn:log, info:log, debug:log},
    setTimeout(fn, ms) {
      const handle = {fn, at: now + ms}
      timers.set(handle, handle.at)
      return handle
    },
    clearTimeout(handle) { timers.delete(handle) },
  })
  const stop = api.listen(status => updates.push(status),
    (matched, message) => results.push({matched, message}), options.allowed ?? (() => true), options.phrase)
  await setImmediate()
  return {
    starts, finishes, cancelled, updates, results, stop, validPhrase: api.validPhrase,
    async state(event = completed) { callbacks.state?.(event); await setImmediate() },
    async error(event) { callbacks.error?.(event); await setImmediate() },
    async segment(isFinal, text = '开锁') {
      callbacks.result?.({...recording, segmentId:'1', revision:1, text, isFinal})
      await setImmediate()
    },
    async advance(ms) {
      const until = now + ms
      for (let count = 0; ; count++) {
        assert.ok(count < 1000, 'timer loop')
        const timer = [...timers.keys()].sort((a,b) => a.at - b.at)[0]
        if (!timer || timer.at > until) break
        timers.delete(timer)
        now = timer.at
        timer.fn()
        await setImmediate()
      }
      now = until
    },
    clean() {
      assert.equal(timers.size, 0)
      assert.equal(active.size, 0)
      assert.ok(results.length <= 1)
      assert.ok(starts.length <= 1, 'no automatic retry')
      assert.ok(starts.every(call => call.source === 'glasses'))
      assert.ok(finishes.every(id => id === recording.sessionId))
      assert.doesNotMatch(JSON.stringify([updates,results,logs]), /PRIVATE_ASR_DETAIL/)
      if (options.phrase === '芝麻开门')
        assert.doesNotMatch(JSON.stringify([updates,results,logs]), /芝麻开门/)
    },
  }
}

test('only the whole glasses final with optional surrounding whitespace and one final period matches', async () => {
  for (const text of ['开锁', '开锁。', '开锁.', '  开锁。 \n', '\t开锁  ']) {
    const host = await simulate({finish:{...completed,text}})
    assert.equal(host.starts.length, 1)
    assert.equal(host.results.length, 0)
    await host.state()
    await host.state() // duplicate or delayed host event
    assert.deepEqual(host.finishes, ['current'])
    assert.deepEqual(host.results.map(r => r.matched), [true])
    host.clean()
  }
})

test('valid custom phrases use the same exact matching rules as the default', async () => {
  for (const phrase of ['芝麻开门', 'Go', '门1', 'A1234567890门', '星河abc123']) {
    const host = await simulate({phrase, finish:{...completed,text:` \t${phrase}。\n`}})
    assert.equal(host.validPhrase(phrase), true)
    await host.state()
    assert.deepEqual(host.results.map(r => r.matched), [true])
    host.clean()
  }
})

test('custom phrases reject old commands, partial or negated matches and changes in case', async () => {
  for (const text of ['开锁', '不要芝麻开门', '芝麻开', '芝麻开门吧', '芝麻 开门', '芝麻开门 。',
    '芝麻开门！', '芝麻开门。。', 'go']) {
    const phrase = text === 'go' ? 'Go' : '芝麻开门'
    const host = await simulate({phrase,finish:{...completed,text}})
    await host.segment(false, phrase)
    await host.segment(true, phrase)
    assert.deepEqual(host.results, [])
    await host.state()
    assert.deepEqual(host.results, [{matched:false, message:'请完整说出已设置的口令'}])
    host.clean()
  }
})

test('invalid settings fail before the microphone starts, without trying the default', async () => {
  for (const phrase of [null, false, 42, {}, ['开锁'], '', '开', '123456', 'A123456789012',
    ' 开锁', '开 锁', '开锁\n', '开锁。', '芝麻-开门', '开\u200b锁', 'ＡＢ', '门🚪']) {
    const host = await simulate({phrase})
    assert.equal(host.validPhrase(phrase), false)
    assert.equal(host.validPhrase(undefined), false)
    assert.deepEqual(host.updates, [])
    assert.deepEqual(host.starts, [])
    await host.state()
    assert.deepEqual(host.results.map(r => r.matched), [false])
    host.clean()
  }
})

test('a matching custom phrase from the phone microphone is rejected', async () => {
  const phrase = '芝麻开门'
  const host = await simulate({phrase, finish:{...completed,text:phrase,source:'phone'}})
  await host.state()
  assert.deepEqual(host.results.map(r => r.matched), [false])
  host.clean()
})

test('reject negation, extra words, embedded whitespace, punctuation and incomplete results', async () => {
  for (const text of ['不要开锁','请开锁','开锁吗','开锁再关门','开 锁','开\n锁','开锁？',
    '开锁！','开锁..','开锁。.', '开锁开锁','“开锁”','开\u200b锁','PRIVATE_ASR_DETAIL','',undefined]) {
    const host = await simulate({finish:{...completed,text}})
    await host.state()
    assert.deepEqual(host.results.map(r => r.matched), [false])
    host.clean()
  }
})

test('segments and other session events cannot substitute for the complete final', async () => {
  const host = await simulate({finish:{...completed,text:'不要开锁'}})
  await host.segment(false)
  await host.segment(true)
  await host.state({...completed, sessionId:'previous'})
  await host.error({sessionId:'previous',code:'DISCONNECTED',message:'PRIVATE_ASR_DETAIL'})
  assert.deepEqual(host.finishes, [])
  assert.deepEqual(host.results, [])
  await host.state()
  assert.deepEqual(host.results.map(r=>r.matched), [false])
  host.clean()
})

test('reject mismatched source, session or final state even for matching text', async () => {
  for (const finish of [{...completed,source:'phone'}, {...completed,sessionId:'previous'},
    {...completed,state:'recognizing'}]) {
    const host = await simulate({finish})
    await host.state()
    assert.deepEqual(host.results.map(r=>r.matched), [false])
    host.clean()
  }
  const host = await simulate({start:{...recording,source:'phone'}})
  await host.state()
  assert.deepEqual(host.results.map(r=>r.matched), [false])
  host.clean()
})

test('no glasses mic, no service, permission rejection or disconnect never trigger retries', async () => {
  for (const config of [{caps:{sources:['phone']}},{caps:{available:false}},{denied:true},{}]) {
    const host = await simulate(config)
    if (!config.caps && !config.denied)
      await host.error({sessionId:'current',code:'DISCONNECTED',message:'PRIVATE_ASR_DETAIL'})
    await host.advance(60000)
    await host.state()
    assert.equal(host.starts.length, config.caps ? 0 : 1)
    assert.deepEqual(host.results.map(r=>r.matched), [false])
    host.clean()
  }
})

test('at the recording deadline cancel the mic and discard any delayed matching result', async () => {
  for (const maxDurationMs of [30000, 6600]) {
    const host = await simulate({caps:{maxDurationMs}})
    await host.advance(Math.min(15000,maxDurationMs)-1)
    assert.deepEqual(host.cancelled, [])
    assert.deepEqual(host.results, [])
    await host.advance(1)
    await host.state()
    assert.deepEqual(host.cancelled, ['current'])
    assert.deepEqual(host.results.map(r=>r.matched), [false])
    host.clean()
  }
})

test('visibility is checked again after asynchronous capability and recognition calls', async () => {
  for (const stage of ['before','capabilities','finish']) {
    let visible = stage !== 'before'
    const hold = Promise.withResolvers()
    const host = await simulate({allowed:()=>visible,[stage]:hold.promise})
    if (stage === 'finish') await host.state()
    visible = false
    hold.resolve(stage === 'finish' ? completed : caps)
    await setImmediate()
    if (stage !== 'finish') assert.equal(host.starts.length,0)
    assert.ok(!host.results.some(r=>r.matched))
    host.stop()
    host.clean()
  }
})

test('explicit cancellation is silent even with unresolved start or final and stale callbacks', async () => {
  for (const stage of ['start','recording','finish']) {
    const hold = Promise.withResolvers()
    const host = await simulate({[stage]:hold.promise})
    if (stage === 'finish') await host.state()
    const count = host.updates.length
    host.stop()
    host.stop()
    hold.resolve(stage === 'finish' ? completed : recording)
    await setImmediate()
    await host.state()
    assert.deepEqual(host.results, [])
    assert.equal(host.updates.length,count)
    assert.deepEqual(host.cancelled,['current'])
    host.clean()
  }
})

test('a stalled finish cannot deliver success after its timeout', async () => {
  const hold = Promise.withResolvers()
  const host = await simulate({finish:hold.promise})
  await host.state()
  assert.deepEqual(host.finishes,['current'])
  await host.advance(60000)
  hold.resolve(completed)
  await setImmediate()
  assert.deepEqual(host.results.map(r=>r.matched),[false])
  host.clean()
})

test('a completion without a prior recording, or from another source, is not actionable', async () => {
  for (const started of [false,true]) {
    const host = await simulate({start: started ? recording : {...recording,state:'starting'}})
    await host.state(started ? {...completed,source:'phone'} : completed)
    assert.deepEqual(host.finishes,[])
    assert.ok(!host.results.some(r=>r.matched))
    host.stop()
    host.clean()
  }
})

test('recording and completion queued before start returns are scoped to its session', async () => {
  const hold = Promise.withResolvers()
  const host = await simulate({start:hold.promise})
  await host.state({...completed,sessionId:'stale'})
  await host.state(recording)
  await host.state(completed)
  assert.deepEqual(host.results,[])
  hold.resolve({...recording,state:'starting'})
  await setImmediate()
  assert.deepEqual(host.finishes,['current'])
  assert.deepEqual(host.results.map(r=>r.matched),[true])
  host.clean()
})
