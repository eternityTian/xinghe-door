import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import ts from 'typescript'

const code = ts.transpileModule(readFileSync(new URL('../src/speech.ts', import.meta.url),'utf8'), {
  compilerOptions:{module:ts.ModuleKind.CommonJS, target:ts.ScriptTarget.ES2022},
}).outputText
async function simulate(text, cap = 30000) {
  const api = {}, events = [], done = [], discarded = []
  let onState, timer, now = 0
  const recording = {sessionId:'test',source:'glasses',state:'recording'}
  const speechRecognition = {
    capabilities:async () => ({available:true, sources:['glasses'], maxDurationMs:cap}),
    onState(fn) { onState=fn; return () => {} },
    onError() { return () => {} },
    start:async ({source}) => { assert.equal(source,'glasses'); return recording },
    finish:async () => ({...recording, state:'completed', text}),
    cancel:async id => { discarded.push(id) },
  }
  runInNewContext(code, {
    exports:api, require:() => ({speechRecognition}), Date:{now:()=>now},
    setTimeout(fn,ms) { timer={fn,ms}; return timer },
    clearTimeout(t) { if (timer === t) timer=undefined },
  })
  const stop = api.listen(event=>events.push(event), (ok,message)=>done.push({ok,message}),'查询门锁电量')
  await setImmediate()
  return { stop, done, events, discarded,
    elapsed:()=>now,
    async end() { onState({...recording,state:'completed'}); await setImmediate() },
    async tick() { now+=timer.ms; timer.fn(); await setImmediate() },
  }
}

test('15 seconds from recording, shortened if the host sets a lower cap', async () => {
  for (const cap of [30000,6600]) {
    const speech = await simulate('查询门锁电量。',cap)
    for (let i=0;i<15 && speech.done.length===0;i++) await speech.tick()
    assert.equal(speech.elapsed(),Math.min(cap,15000))
    assert.equal(speech.done.length,1)
    assert.equal(speech.done[0].ok,true)
  }
})
test('only a whole final command may request the battery',async()=>{
  for (const text of ['不要查询门锁电量','打卡','查询门锁','查询门锁电量并开锁','']) {
    const speech=await simulate(text)
    await speech.end()
    assert.equal(speech.done[0].ok,false)
  }
})
test('leaving the glasses scene discards a late completion',async()=>{
  const speech=await simulate('查询门锁电量')
  speech.stop()
  await speech.end()
  assert.deepEqual(speech.discarded,['test'])
  assert.deepEqual(speech.done,[])
})
