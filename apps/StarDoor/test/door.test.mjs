import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import * as aes from '@noble/ciphers/aes.js'
import { createCipheriv, createHmac } from 'node:crypto'
import ts from 'typescript'

const code = ts.transpileModule(readFileSync(new URL('../src/door.ts', import.meta.url), 'utf8'), {
  compilerOptions:{module:ts.ModuleKind.CommonJS, target:ts.ScriptTarget.ES2022},
}).outputText

// Synthetic K and the Android interoperability vector. No live credentials or network.
const pin = '012345678901'
const c = '22'.repeat(16), s = '33'.repeat(16), tag = '44'.repeat(16)
const mac = (text, secret = key) => createHmac('sha256', secret).update(text).digest('hex')
const key = mac('LINK '+c+' '+s, pin)
const slot = 'door.paired.v1'
const proof = 'PROVE '+mac('PROVE '+c+' '+s)+'\n'
const paired = 'PAIRED '+mac('PAIRED '+c+' '+s)+'\n'
const challenge = 'CHALLENGE '+s+'\n'
const binding = mac('XINGHE LOCAL BINDING v1')
const lease = { alias:'PRIVATE_ALIAS', lockId:314, keyId:159, mac:'01:23:45:67:89:AB',
  start:1699999900000, end:1700003600000, issued:1699999990000, expiresAt:1700000900000,
  lockData:'PRIVATE_钥匙+/=' }
const iv = Buffer.alloc(12,0x22)
const context = (mode, automatic = false, client = c) =>
  ['BLE2',automatic?'AUTO':'VOICE',client,s,mode,tag].join(' ')
const offer = (mode, client = c, automatic = false) =>
  ['OFFER2',s,mode,tag,mac('OFFER2 '+context(mode,automatic,client))].join(' ')+'\n'
// Compute the independent reference wire vectors with Node OpenSSL instead of the RApp library.
function vector(mode, automatic = false, input = lease) {
  const {alias, lockData, ...meta} = input
  const ctx = context(mode,automatic)
  const cipher = createCipheriv('aes-256-gcm',Buffer.from(mac('KEY2 '+ctx),'hex'),iv)
  cipher.setAAD(Buffer.from('COMMIT2 '+ctx))
  const encrypted = Buffer.concat([cipher.update(JSON.stringify(mode === 'TEST' ? meta : {...meta, lockData})),cipher.final()])
  const tag = cipher.getAuthTag()
  return {
    line:'COMMIT2 '+iv.toString('hex')+' '+Buffer.concat([encrypted,tag]).toString('base64')+'\n',
    receipt:ctx+' '+iv.toString('hex')+' '+tag.toString('hex'),
  }
}
const commit = (mode, automatic = false) => vector(mode,automatic).line
const reply = (mode, value, automatic = false) =>
  'DONE2 '+value+' '+mac('DONE2 '+vector(mode,automatic).receipt+' '+value)+'\n'
const fixedOffer = offer('VOICE'), fixedCommit = commit('VOICE'), fixedDone = reply('VOICE',1)
const frame = text => new TextEncoder().encode(text)
const failure = () => { throw Error('PRIVATE_TRANSPORT_DETAIL') }

// A new module and clock per host, so no two tests share in-memory approval.
// A caller can pass the same Map to model a second cold start with local cooldown.
function host({saved = key, store = new Map([[slot,saved]]), connect, send, reserve, fail} = {}) {
  const api = {}, clients = [], progress = [], modes = [], receipts = [], logs = [], timers = new Set()
  let now = 1700000000000, visible = true
  class TcpSocket {
    events = new Map()
    writes = []
    closed = false
    constructor() { clients.push(this) }
    listen(name,fn) { this.events.set(name,fn); return () => this.events.delete(name) }
    onData(fn) { return this.listen('data',fn) }
    onError(fn) { return this.listen('error',fn) }
    onClose(fn) { return this.listen('close',fn) }
    async connect(options) { this.options = {...options}; await connect?.() }
    async send(bytes) {
      const text = new TextDecoder().decode(bytes)
      this.writes.push(text)
      await send?.(text)
    }
    async close() { this.closed = true }
    async data(text, fragmented = false) {
      const onData = this.events.get('data')
      assert.equal(typeof onData,'function')
      if (fragmented) for (const byte of frame(text)) onData(Uint8Array.of(byte))
      else onData(frame(text))
      await setImmediate()
    }
  }
  const storage = {
    async get(name) {
      if (fail === 'get') failure()
      return store.get(name) ?? null
    },
    async set(name,value) {
      if (fail === 'set') failure()
      if (name !== slot) await reserve?.()
      store.set(name,value)
    },
    async remove(name) { store.delete(name) },
  }
  const sdk = { TcpSocket, Buffer, TextEncoder, storage, crypto:{createHmac,randomBytes:n=>Buffer.alloc(n,0x22)} }
  const log = (...args) => logs.push(args)
  runInNewContext(code, {
    exports:api,
    require(name) { if (name === '@noble/ciphers/aes.js') return aes; assert.equal(name,'rapp'); return sdk },
    console:{log,info:log,warn:log,error:log,debug:log},
    Date:{now:()=>now},
    setTimeout(fn,ms) { const t = {fn,at:now+ms}; timers.add(t); return t },
    clearTimeout(t) { timers.delete(t) },
  })
  return {
    api, store, clients, progress, modes, receipts,
    get client() { return clients.at(-1) },
    get codes() { return receipts.map(([value])=>value) },
    setVisible(value) { visible = value },
    async pair(digits = pin) {
      api.pair(digits,(...args)=>receipts.push(args))
      await setImmediate()
    },
    async request(automatic = false, data = lease, expected = binding) {
      const control = api.request(()=>visible, (state,mode)=>{ progress.push(state); modes.push(mode) },
        (...args)=>receipts.push(args),now,automatic,data,expected)
      await setImmediate()
      return control
    },
    async advance(ms, runTimers = true) {
      const until = now + ms
      for (let i = 0; runTimers; i++) {
        assert.ok(i < 1000, 'timer loop')
        const t = [...timers].sort((a,b)=>a.at-b.at)[0]
        if (!t || t.at > until) break
        timers.delete(t)
        now = t.at
        t.fn()
        await setImmediate()
      }
      now = until
    },
    clean() {
      assert.equal(timers.size,0)
      assert.equal(logs.length,0)
      for (const socket of clients) {
        assert.equal(socket.events.size,0)
        assert.ok(socket.closed)
        assert.ok(socket.writes.every(line=>!line.includes(pin) && !line.includes(key) && !line.includes('PRIVATE_') && !line.includes(lease.mac)))
      }
      assert.doesNotMatch(JSON.stringify([progress,receipts]),
        /[0-9a-f]{32}|012345678901|PRIVATE_TRANSPORT_DETAIL|OFFER2? |COMMIT2? |DONE2? |BLE2 |LINK |PROVE |PAIRED |DOOR |AUTO /)
    },
  }
}

test('leading zero pairing, fragmented proof, peer authentication before persistence and local forget',async()=>{
  const app = host({saved:null})
  assert.equal(await app.api.isPaired(), false)
  await app.pair()
  const socket = app.client
  assert.equal(socket.options.host,'127.0.0.1')
  assert.equal(socket.options.port,38781)
  await socket.data(challenge,true)
  assert.deepEqual(socket.writes,['LINK '+c+'\n',proof])
  assert.equal(await app.api.isPaired(),false)
  await socket.data(paired,true)
  assert.deepEqual(app.codes,[true])
  assert.equal(app.store.get(slot),key)
  assert.equal(await app.api.isPaired(),true)
  await app.api.forget()
  assert.equal(await app.api.isPaired(),false)
  app.clean()
})

test('invalid digits, wrong code, failed storage or invalid proof never establish a pairing',async()=>{
  for (const digits of ['', '12345678901a', '0123456789012', '12345678901']) {
    const app = host({saved:null})
    await app.pair(digits)
    assert.equal(app.clients.length,0)
    assert.deepEqual(app.codes,[false])
    app.clean()
  }
  for (const [digits,line,fail] of [[pin,'DENIED\n'],[pin,proof],[pin,paired+paired],
    ['012345678902',paired],[pin,paired,'set']]) {
    const app = host({saved:null,fail})
    await app.pair(digits)
    await app.client.data(challenge)
    await app.client.data(line)
    assert.deepEqual(app.codes,[false])
    assert.equal(await app.api.isPaired(),false)
    app.clean()
  }
})

test('no socket for missing, corrupted or inaccessible authorization', async()=>{
  for (const config of [{saved:null},{saved:'invalid'},{fail:'get'}]) {
    const app = host(config)
    await app.request()
    assert.equal(app.clients.length,0)
    assert.deepEqual(app.codes,[null])
    app.clean()
  }
})

test('Android VOICE vector, fragmented offer and reply, one commit even with duplicate callbacks',async()=>{
  const app = host()
  await app.request()
  const socket = app.client
  assert.equal(socket.options.host,'127.0.0.1')
  assert.equal(socket.options.port,38782)
  assert.deepEqual(socket.writes,['BLE2 VOICE '+c+'\n'])
  await socket.data(fixedOffer,true)
  await setImmediate()
  assert.deepEqual(socket.writes,['BLE2 VOICE '+c+'\n', fixedCommit])
  assert.deepEqual(app.progress,['committed'])
  const stale = socket.events.get('data')
  await socket.data(fixedDone,true)
  stale(frame(fixedDone))
  await setImmediate()
  assert.deepEqual(app.codes,[1])
  app.clean()
})

test('Android AUTO vectors cover both real mode and rehearsal with fragmented frames',async()=>{
  for (const [mode,code] of [['AUTO',1],['TEST',2]]) {
    const app = host()
    await app.request(true)
    const socket = app.client
    assert.equal(socket.options.host,'127.0.0.1')
    assert.equal(socket.options.port,38782)
    assert.deepEqual(socket.writes,['BLE2 AUTO '+c+'\n'])
    await socket.data(offer(mode,c,true),true)
    assert.deepEqual(socket.writes,['BLE2 AUTO '+c+'\n',commit(mode,true)])
    assert.deepEqual(app.progress,['committed'])
    assert.deepEqual(app.modes,[mode])
    await socket.data(reply(mode,code,true),true)
    assert.deepEqual(app.codes,[code])
    assert.equal(await app.api.coolingDown(),mode !== 'TEST')
    app.clean()
  }
})

test('AUTO and DOOR cannot substitute each other, even with a valid proof for a shared TEST mode',async()=>{
  for (const [automatic,line] of [
    [true,fixedOffer], [true,offer('VOICE',c,true)], [true,offer('AUTO')], [true,offer('TEST')],
    [false,offer('AUTO',c,true)], [false,offer('AUTO')], [false,offer('TEST',c,true)],
    [true,offer('AUTO',s,true)], [true,'DENIED\n'],
  ]) {
    const app = host()
    await app.request(automatic)
    await app.client.data(line)
    await app.advance(60000)
    assert.equal(app.clients.length,1)
    assert.deepEqual(app.client.writes,[(automatic?'BLE2 AUTO ':'BLE2 VOICE ')+c+'\n'])
    assert.deepEqual(app.progress,[])
    assert.deepEqual(app.codes,[null])
    assert.equal(await app.api.coolingDown(),false)
    app.clean()
  }
})

test('a legacy server closing after AUTO never causes a DOOR fallback',async()=>{
  const app = host()
  await app.request(true)
  app.client.events.get('close')()
  await app.advance(60000)
  assert.equal(app.clients.length,1)
  assert.deepEqual(app.client.writes,['BLE2 AUTO '+c+'\n'])
  assert.deepEqual(app.codes,[null])
  app.clean()
})

test('AUTO postcommit failures stay unknown and suppress another request in either mode',async()=>{
  for (const [mode,line] of [
    ['AUTO',fixedDone],['AUTO',reply('AUTO',2,true)],['TEST',reply('TEST',1,true)],
    ['TEST',reply('TEST',2)],['AUTO',null],
  ]) {
    const app = host()
    await app.request(true)
    await app.client.data(offer(mode,c,true))
    assert.equal(app.client.writes[1],commit(mode,true))
    if (line) await app.client.data(line)
    else await app.advance(30001)
    assert.deepEqual(app.codes,[-4])
    await app.request(false)
    await app.request(true)
    assert.equal(app.clients.length,1)
    assert.deepEqual(app.codes,[-4,null,null])
    app.clean()
  }
})

test('a correctly signed PRESS offer is unsupported and cannot commit',async()=>{
  const app = host()
  await app.request()
  await app.client.data(offer('PRESS'))
  assert.deepEqual(app.progress,[])
  assert.deepEqual(app.codes,[null])
  await app.advance(10000)
  assert.deepEqual(app.client.writes,['BLE2 VOICE '+c+'\n'])
  app.clean()
})

test('TEST cannot report a physical success, and only authenticated canonical results count',async()=>{
  for (const [mode,value,expected] of [
    ['TEST',2,2],['TEST',1,-4],['VOICE',2,-4],['VOICE',0,-4],['VOICE',-8,-4],['VOICE','01',-4],
    ...[-1,-2,-3,-4,-5,-6,-7].map(value=>['VOICE',value,value]),
  ]) {
    const app = host()
    await app.request()
    await app.client.data(offer(mode))
    assert.equal(app.client.writes[1],commit(mode))
    await app.client.data(reply(mode,value))
    assert.deepEqual(app.codes,[expected])
    app.clean()
  }
})

test('bad offer, nonce replay, changed mode/tag, malformed line or unsigned denial cannot commit',async()=>{
  for (const line of [offer('UNKNOWN'), offer('VOICE',s), fixedOffer.replace('VOICE','TEST'),
    fixedOffer.replace(tag,c), fixedOffer.replace(s,tag), fixedOffer.replace('\n','\r\n'),
    fixedOffer + fixedOffer, fixedDone, 'DENIED\n','异常\n','x'.repeat(512)+'\n']) {
    const app = host()
    await app.request()
    await app.client.data(line)
    assert.equal(app.client.writes.length,1)
    assert.deepEqual(app.codes,[null])
    assert.deepEqual(app.progress,[])
    app.clean()
  }
})

test('expired offers stop before COMMIT even if timers run late',async()=>{
  for (const [mode,automatic] of [['VOICE',false],['TEST',false],['AUTO',true],['TEST',true]]) {
    for (const runTimers of [true,false]) {
      const app = host()
      await app.request(automatic)
      const onData = app.client.events.get('data')
      await app.advance(4001, runTimers)
      onData(frame(offer(mode,c,automatic)))
      await setImmediate()
      assert.equal(app.client.writes.length,1)
      assert.deepEqual(app.codes,[null])
      app.clean()
    }
  }
})

test('precommit failures are known not sent, with no retries or private exception details', async()=>{
  for (const config of [{connect:failure},{send:failure},{fail:'set'},{}]) {
    const app = host(config)
    await app.request()
    if (config.fail === 'set') await app.client.data(fixedOffer)
    else if (!config.connect && !config.send) app.client.events.get('close')()
    await app.advance(60000)
    assert.equal(app.clients.length,1)
    assert.ok(!app.client.writes.some(text=>text.startsWith('COMMIT2 ')))
    assert.deepEqual(app.codes,[null])
    app.clean()
  }
})

test('commit waits for the cooldown write, then rechecks visibility, cancellation and expiry',async()=>{
  for (const event of ['hidden','cancelled','expired']) {
    const hold = Promise.withResolvers()
    const app = host({reserve:()=>hold.promise})
    const control = await app.request()
    await app.client.data(fixedOffer)
    assert.equal(app.client.writes.length,1)
    if (event === 'hidden') app.setVisible(false)
    if (event === 'cancelled') control.cancel()
    if (event === 'expired') await app.advance(4001,false)
    hold.resolve()
    await setImmediate()
    assert.equal(app.client.writes.length,1)
    assert.deepEqual(app.codes,event === 'cancelled' ? [] : [null])
    app.clean()
  }
})

test('postcommit timeout, failed write, disconnect and integrity errors all mean outcome unknown',async()=>{
  for (const event of ['timeout','late','send','close','error','tampered','mismatch','denied','trailing']) {
    const app = host({send:text=>{ if (event === 'send' && text.startsWith('COMMIT2 ')) failure() }})
    await app.request()
    const socket = app.client
    const stale = socket.events.get('data')
    await socket.data(fixedOffer)
    if (event === 'timeout') await app.advance(30000)
    if (event === 'late') {
      await app.advance(30001,false)
      await socket.data(fixedDone)
    }
    if (event === 'error' || event === 'close') socket.events.get(event)(Error('PRIVATE_TRANSPORT_DETAIL'))
    if (event === 'tampered') await socket.data(fixedDone.replace('DONE2 1','DONE2 -3'))
    if (event === 'mismatch') await socket.data(reply('TEST',1))
    if (event === 'denied') await socket.data('DENIED\n')
    if (event === 'trailing') await socket.data(fixedDone+'x')
    await setImmediate()
    assert.deepEqual(app.codes,[-4],event)
    stale(frame(fixedDone))
    await app.advance(60000)
    assert.deepEqual(app.codes,[-4])
    assert.equal(app.clients.length,1)
    assert.deepEqual(socket.writes,['BLE2 VOICE '+c+'\n', fixedCommit])
    app.clean()
  }
})

test('cancel is silent during connect and while awaiting an offer or a committed reply',async()=>{
  for (const stage of ['connecting','offer','committed']) {
    const hold = Promise.withResolvers()
    const app = host(stage === 'connecting' ? {connect:()=>hold.promise} : {})
    const control = await app.request()
    const socket = app.client
    const late = socket.events.get('data')
    if (stage === 'committed') await socket.data(fixedOffer)
    control.cancel()
    control.cancel()
    hold.resolve()
    await setImmediate()
    await app.advance(1000)
    late?.(frame(stage === 'committed' ? fixedDone : fixedOffer))
    await app.advance(60000)
    assert.equal(socket.writes.length,{connecting:0,offer:1,committed:2}[stage])
    assert.deepEqual(app.codes,[])
    app.clean()
  }
})

test('only one pending request, no second commit in this launch even after the local cooldown',async()=>{
  const app = host()
  const first = app.request()
  const second = app.request()
  await Promise.all([first,second])
  assert.equal(app.clients.length,1)
  assert.deepEqual(app.codes,[null])
  await app.client.data(fixedOffer)
  await app.client.data(fixedDone)
  assert.deepEqual(app.codes,[null,1])
  await app.advance(86400000)
  await app.request()
  assert.equal(app.clients.length,1)
  assert.deepEqual(app.codes,[null,1,null])
  assert.deepEqual(app.progress,['committed'])
  app.clean()
})

test('a new runtime shares the cooldown across modes even when the previous result was lost',async()=>{
  for (const automatic of [false,true]) {
    const first = host()
    await first.request(automatic)
    await first.client.data(automatic ? offer('AUTO',c,true) : fixedOffer)
    first.client.events.get('close')()
    assert.deepEqual(first.codes,[-4])
    first.clean()
    const second = host({store:first.store})
    await second.request(false)
    await second.request(true)
    assert.equal(second.clients.length,0)
    assert.deepEqual(second.codes,[null,null])
    second.clean()
  }
})

test('BLE2 rejects legacy offers, local pair mismatch and pair rotation before the encrypted write', async () => {
  const old = host()
  await old.request()
  await old.client.data('OFFER '+s+' VOICE '+tag+' '+mac('OFFER '+[c,s,'VOICE',tag].join(' '))+'\n')
  assert.deepEqual(old.client.writes,['BLE2 VOICE '+c+'\n'])
  assert.deepEqual(old.codes,[null])
  old.clean()
  for (const expected of ['', 'b'.repeat(64)]) {
    const h = host()
    await h.request(false,lease,expected)
    assert.equal(h.clients.length,0)
    assert.deepEqual(h.codes,[null])
    h.clean()
  }
  for (const event of ['offered','reserved']) {
    const h = host({reserve:()=>{ if (event === 'reserved') h.store.set(slot,'b'.repeat(64)) }})
    await h.request()
    if (event === 'offered') h.store.delete(slot)
    await h.client.data(fixedOffer)
    assert.equal(h.client.writes.length,1)
    assert.deepEqual(h.progress,[])
    assert.deepEqual(h.codes,[null])
    h.clean()
  }
})

test('invalid or expired lease never commits, including a lease expiring during reservation', async () => {
  for (const patch of [{issued:1700000000001}, {expiresAt:1700000000000}, {start:0}, {keyId:-1},
    {mac:'PRIVATE_BAD_ADDRESS'}, {mac:'00:00:00:00:00:00'}, {end:253402272000000},
    {lockData:''}, {lockData:'锁'.repeat(21846)}]) {
    const h = host()
    await h.request(false,{...lease,...patch})
    assert.equal(h.clients.length,0)
    assert.deepEqual(h.codes,[null])
    h.clean()
  }
  const h = host({reserve:()=>h.advance(50,false)})
  await h.request(false,{...lease,expiresAt:1700000000050})
  await h.client.data(fixedOffer)
  assert.equal(h.client.writes.length,1)
  assert.deepEqual(h.progress,[])
  assert.deepEqual(h.codes,[null])
  h.clean()
})

test('TEST encrypts only allowlisted target metadata regardless of extra credentials or lockData', async () => {
  for (const automatic of [false,true]) {
    const h = host()
    await h.request(automatic,{...lease,lockData:'PRIVATE_OTHER',alias:'PRIVATE_CHANGED',extra:'PRIVATE_ACCESS'})
    await h.client.data(offer('TEST',c,automatic))
    assert.equal(h.client.writes[1],commit('TEST',automatic))
    await h.client.data(reply('TEST',2,automatic))
    assert.deepEqual(h.codes,[2])
    h.clean()
  }
})

test('real metadata is snapshotted, large encrypted records use bounded chunks with one LF', async () => {
  for (const large of ['锁'.repeat(21845)+'!', '\u0001'.repeat(65535)+'!']) {
    const h = host()
    const input = {...lease,lockData:large}
    const expected = vector('VOICE',false,input).line
    input.extra = 'PRIVATE_TOKEN'
    await h.request(false,input)
    input.lockData = 'PRIVATE_MUTATED'
    await h.client.data(fixedOffer)
    const chunks = h.client.writes.slice(1)
    assert.ok(chunks.length > 1)
    assert.ok(chunks.every(chunk=>chunk.length <= 16384))
    assert.equal(chunks.join(''),expected)
    assert.equal(chunks.join('').split('\n').length,2)
    await h.advance(30000)
    assert.deepEqual(h.codes,[-4])
    h.clean()
  }
})

test('a receipt for another ciphertext cannot settle the current operation', async () => {
  const h = host()
  await h.request(false,{...lease,lockData:'PRIVATE_CHANGED'})
  await h.client.data(fixedOffer)
  await h.client.data(fixedDone)
  assert.deepEqual(h.codes,[-4])
  h.clean()
})

test('cancel during a chunked submission stops further delivery and cannot retry', async () => {
  const gate = Promise.withResolvers()
  const h = host({send:text=>{ if (text.startsWith('COMMIT2 ')) return gate.promise }})
  const op = await h.request(false,{...lease,lockData:'A'.repeat(65536)})
  await h.client.data(fixedOffer)
  assert.equal(h.client.writes.length,2)
  assert.ok(!h.client.writes[1].includes('\n'))
  op.cancel()
  gate.resolve()
  await setImmediate()
  await h.request()
  assert.equal(h.clients.length,1)
  assert.equal(h.client.writes.length,2)
  assert.deepEqual(h.codes,[null])
  h.clean()
})
