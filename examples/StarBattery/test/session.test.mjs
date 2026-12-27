import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import ts from 'typescript'

const code = ts.transpileModule(readFileSync(new URL('../src/session.ts', import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText

function setup(paired = false) {
  const api = {}, listens = [], reads = [], attempts = []
  let now = 1000, removed = 0
  function track(list, item) {
    list.push(item)
    return () => { item.cancelled = true }
  }
  const modules = {
    './speech': { listen: (update, done) => track(listens, {update,done}) },
    './battery': {
      async isPaired() { return paired },
      pair: (pin,done) => attempts.push({pin,done}),
      async forget() { removed++ },
      query: done => track(reads, {done}),
    },
  }
  runInNewContext(code, {exports:api,require:name=>modules[name],Date:{now:()=>now}})
  return {app:api.session,listens,reads,attempts,get removed(){return removed},advance(ms){now+=ms}}
}

test('pairing requires exact digits and authenticated success, with no automatic mic on approval',async()=>{
  const {app,listens,attempts} = setup()
  await app.load()
  app.visible(true)
  app.voice()
  app.pairPhone('01234567890x')
  assert.equal(attempts.length,0)
  app.pairPhone('012345678901')
  app.pairPhone('012345678901')
  assert.equal(attempts.length,1)
  app.voice()
  attempts[0].done(false,'配对失败')
  app.visible(true)
  app.voice()
  assert.equal(app.paired,false)
  app.pairPhone('001234567891')
  attempts[1].done(true,'配对成功')
  assert.equal(app.paired,true)
  app.visible(true)
  assert.equal(listens.length,0)
  app.voice()
  assert.equal(listens.length,1)
})

test('one fresh visible launch, no retry on resume, read only after final command',async()=>{
  const {app,listens,reads} = setup(true)
  await app.load()
  assert.equal(listens.length,0)
  app.visible(true)
  app.visible(true)
  listens[0].update('正在听')
  assert.equal(app.detail,'正在听')
  assert.equal(listens.length,1)
  assert.equal(reads.length,0)
  listens[0].done(false,'未匹配')
  assert.equal(reads.length,0)
  app.visible(false)
  app.visible(true)
  assert.equal(listens.length,1)
  for (const [percent,broadcast] of [[0,false],[77,true]]) {
    app.voice()
    assert.ok(!app.title.includes('%'))
    listens.at(-1).done(true,'已识别')
    assert.equal(app.phase,'reading')
    reads.at(-1).done({percent,broadcast},'')
    assert.ok(app.title.includes(percent+'%'))
    assert.equal(app.detail,broadcast?'广播参考':'蓝牙实测')
  }
  app.voice()
  listens.at(-1).done(true,'已识别')
  reads.at(-1).done(null,'手机超时')
  assert.ok(!app.title.includes('%'))
  assert.equal(app.detail,'手机超时')
})

test('hiding glasses cancels listening and late completions cannot change subsequent attempts',async()=>{
  const {app,listens,reads} = setup(true)
  await app.load()
  app.visible(true)
  app.visible(false)
  assert.ok(listens[0].cancelled)
  app.visible(true)
  app.voice()
  listens[0].done(true,'已识别')
  assert.equal(reads.length,0)
  listens[1].done(true,'已识别')
  app.voice()
  assert.ok(reads[0].cancelled)
  app.voice()
  reads[0].done({percent:100,broadcast:false},'')
  assert.equal(app.phase,'speech')
  assert.ok(!app.title.includes('%'))
})

test('expired startup, explicit unpair, and manually retrying without a pairing',async()=>{
  const test = setup(true)
  const {app,listens} = test
  await app.load()
  test.advance(10001)
  app.visible(true)
  assert.equal(listens.length,0)
  await app.unpair()
  assert.equal(test.removed,1)
  assert.equal(app.paired,false)
  app.visible(true)
  app.voice()
  assert.equal(listens.length,0)
})
