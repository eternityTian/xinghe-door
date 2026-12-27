import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import ts from 'typescript'

const code = ts.transpileModule(readFileSync(new URL('../src/session.ts', import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText

function setup(tag = '') {
  const api = {}
  const transmissions = [], listens = [], saved = [], reads = []
  function track(list, item) {
    list.push(item)
    return () => { item.cancelled = true }
  }
  const modules = {
    rapp: { storage: { get: async () => [], set: async (_, rows) => saved.push(rows) } },
    './transport': { ping: (source, done) => track(transmissions, {source, done}) },
    './speech': { listen: (update, done, phrase) => track(listens, {update, done, phrase}) },
    './battery': { fingerprint: async () => tag, query: done => track(reads, {done}) },
  }
  runInNewContext(code, { exports: api, require: name => modules[name] })
  return { app: api.session, transmissions, listens, saved, reads }
}

const success = {id:'g9999999999999abc123', ok:true, message:'手机往返成功', ms:31}

test('phone self-test and an idle launch never count as glasses traffic', async () => {
  const {app, transmissions, listens} = setup()
  await app.load()
  assert.equal(listens.length, 0)
  assert.equal(transmissions.length, 0)
  app.send('p')
  app.stopGlasses()
  assert.ok(!transmissions[0].cancelled)
  transmissions[0].done({...success,id:'p9999999999999abc123'})
  assert.equal(app.attempts, 0)
  assert.equal(app.replies, 0)
  assert.match(app.title,/自检/)
})

test('one in-flight request at a time, timeout is never counted as a reply', async () => {
  const {app, transmissions, listens, saved} = setup()
  app.send('g')
  app.send('g')
  app.voice()
  assert.equal(listens.length, 0)
  assert.equal(transmissions.length, 1)
  transmissions[0].done({...success,ok:false,message:'超时'})
  assert.equal(app.replies, 0)
  app.send('g')
  transmissions[1].done(success)
  assert.equal(app.attempts, 2)
  assert.equal(app.replies, 1)
  assert.match(app.detail, /#ABC123/)
  await setImmediate()
  assert.equal(saved.at(-1).length, 2)
  assert.ok(!JSON.stringify(saved).includes(success.id))
})

test('no voice transmission before a final match, and closing cancels pending work', () => {
  const {app, transmissions, listens} = setup()
  app.voice()
  app.stopGlasses()
  assert.ok(listens[0].cancelled)
  app.voice()
  listens[1].done(false,'未匹配')
  assert.equal(transmissions.length, 0)
  app.voice()
  listens[2].done(true,'已匹配')
  assert.equal(transmissions[0].source, 'v')
  app.stopGlasses()
  assert.ok(transmissions[0].cancelled)
  assert.equal(app.replies, 0)
  assert.equal(app.phase,'idle')
})

test('one visible startup, exact command, no stale battery on retry', async () => {
  const {app, reads, listens, transmissions} = setup('FEEDCAFE')
  await app.load()
  assert.equal(listens.length, 0)
  app.visible(true)
  app.visible(true)
  assert.equal(listens.length, 1)
  assert.equal(listens[0].phrase, '查询门锁电量')
  assert.equal(reads.length, 0)
  listens[0].done(true, 'OK')
  assert.equal(reads.length, 1)
  assert.equal(app.phase, 'reading')
  assert.equal(transmissions.length, 0)
  reads[0].done(0, 'OK')
  assert.equal(app.title, '门锁电量  0%')
  app.visible(false)
  app.visible(true)
  assert.equal(listens.length, 1)
  app.voice(true)
  assert.ok(!app.title.includes('%'))
  listens[1].done(true, 'OK')
  reads[1].done(null, '手机读取超时')
  assert.equal(app.title, '未读到电量')
  assert.equal(app.detail,'手机读取超时')
})

test('first use waits for setup, hidden glasses cancel listening, mismatch never queries', async () => {
  const unpaired = setup()
  await unpaired.app.load()
  unpaired.app.visible(true)
  assert.equal(unpaired.listens.length, 0)
  const {app, reads, listens} = setup('FACEBEEF')
  await app.load()
  app.visible(true)
  app.visible(false)
  assert.equal(listens[0].cancelled, true)
  app.voice(true)
  listens[1].done(false, '未听清')
  assert.equal(app.phase, 'idle')
  assert.equal(reads.length, 0)
})
