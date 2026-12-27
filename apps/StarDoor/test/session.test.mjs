import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import ts from 'typescript'

function compile(name) {
  return ts.transpileModule(readFileSync(new URL('../src/'+name+'.ts', import.meta.url),'utf8'), {
    compilerOptions:{module:ts.ModuleKind.CommonJS, target:ts.ScriptTarget.ES2022},
  }).outputText
}
const code = compile('session')
const speech = {}
runInNewContext(compile('speech'),{exports:speech,require:()=>({})})
const settings = 'door.preferences.v2'
const build = 'a'.repeat(32)
const bluetooth = 'b'.repeat(64)
const bleId = 'e'.repeat(48)
const network = 'c'.repeat(48)
const start = 1700000000000
const phrase = '芝麻开门'
function prefs(route, automatic = false) {
  const binding = route === 'network' ? network : bluetooth+'/'+bleId
  return {route,phrase,autoFor:automatic ? [build,route,binding].join('/') : ''}
}

// Isolate the session with synthetic bindings, a virtual clock and manually delivered events.
// There is no Fetch, socket, storage backend, real microphone or device in the VM.

async function setup(opts = {}) {
  const api = {}, listens = [], requests = [], pairings = [], timers = new Set()
  const store = opts.store ?? new Map()
  if (opts.prefs !== undefined) store.set(settings,opts.prefs)
  const visible = { glasses:opts.glasses ?? true, phone:opts.phone ?? false }
  let now = opts.now ?? start
  let binding = opts.paired === false ? '' : bluetooth
  let info = opts.noKey ? null : {alias:'测试',binding:opts.bleId ?? bleId,mac:'11:22:33:44:55:66',
    expiresAt:now+600000,end:now+600000}
  const grant = {alias:'模拟锁',expiresAt:now+600000}
  const cloud = {
    saved:opts.saved === undefined ? {grant,binding:network} : opts.saved,
    pending:opts.receipt ?? false, reads:0, seals:0, probes:[], acks:0,
  }
  const validGrant = value => !!value && value.expiresAt > now
  function operation(op) {
    requests.push(op)
    return { cancel() {op.cancelled=true} }
  }
  const modules = {
    rapp:{
      appContext:{isSceneVisible(target) {
        if (opts.unavailable) throw new Error('unavailable')
        return visible[target]
      }},
      storage:{get:async k=>store.get(k)??null,async set(k,v) {
        if (k === opts.failWrite) throw Error('PRIVATE_WRITE')
        store.set(k,v)
      }},
    },
    './build-id':{AUTO_BUILD_ID:opts.build ?? build},
    './door': {
      pairBinding:async()=>binding,
      coolingDown:async()=>Boolean(opts.cooldown),
      pair(_digits, done) {
        pairings.push((ok,message)=>{
          if (ok) binding = 'd'.repeat(64)
          done(ok,message)
        })
      },
      async forget() { binding = '' },
      request(allowed, progress, done, issued, automatic, lease, expectedPair) {
        return operation({route:'bluetooth',allowed,progress,done,issued,automatic,lease,expectedPair})
      },
    },
    './ble': {
      async readBle() { return info },
      async resolveBle(key,signal,force) {
        assert.equal(key,info.binding)
        return opts.resolve ? opts.resolve(signal,info,force) : {...info,lockId:22,keyId:11,lockData:'SYNTHETIC'}
      },
      async clearBle() { info=null },
    },
    './remote': {
      pendingReceipt:async()=>cloud.pending,
      async acknowledge() {
        cloud.acks++
        if (!opts.busy) cloud.pending = false
      },
      remoteRequest(binding,allowed,progress,done,issued) {
        return operation({route:'network',binding,allowed,progress,done,issued})
      },
    },
    './vault': {
      async readGrant() {
        cloud.reads++
        return validGrant(cloud.saved?.grant) ? cloud.saved : null
      },
      async sealGrant(value) {
        cloud.seals++
        cloud.saved = {grant:value,binding:network}
        return network
      },
      async clearGrant() { cloud.saved = null },
    },
    './cloud': {
      validGrant,
      safeMessage:()=> '未通过核验',
      async probe(_input,signal) {
        cloud.probes.push(signal)
        return opts.probe ? opts.probe(signal) : grant
      },
    },
    './speech': {
      validPhrase:speech.validPhrase,
      listen(update,done,allowed,phrase) {
        const op = {update,done,allowed,phrase}
        listens.push(op)
        return ()=>{op.cancelled=true}
      },
    },
  }
  runInNewContext(code,{
    exports:api,require:name=>modules[name],Date:{now:()=>now},AbortController,
    setTimeout(fn,ms) { const t={fn,at:now+ms}; timers.add(t); return t },
    clearTimeout(t) { timers.delete(t) },
  })
  const app = api.session
  await app.load(!opts.args)
  app.watch()
  if (!opts.pending) app.ready()
  return {app,visible,listens,requests,pairings,store,cloud,
    change(target,value) {
      visible[target]=value
      app.changed(target,value)
    },
    tick(ms=1000) {
      now+=ms
      for (const t of timers) if(t.at<=now) {timers.delete(t);t.fn()}
    },
  }
}

test('an explicit successful phone pairing permits manual listening but never starts it',async()=>{
  const {app,pairings,listens,tick,change} = await setup({paired:false})
  app.voice()
  app.pairPhone('012345678901')
  assert.equal(pairings.length,0)
  change('phone',true)
  app.pairPhone('1234')
  assert.equal(pairings.length,0)
  app.pairPhone('012345678901')
  pairings[0](false,'失败')
  app.voice()
  app.pairPhone('012345678901')
  pairings[1](true,'成功')
  await setImmediate()
  change('phone',false)
  tick()
  assert.equal(listens.length,0)
  app.voice()
  assert.equal(listens.length,1)
  app.voice()
  assert.equal(listens[0].cancelled,true)
  change('phone',true)
  await app.unpair()
  change('phone',false)
  app.voice()
  assert.equal(listens.length,1)
})

test('both scenes must be ready, glasses visible and phone hidden for a stable initial launch',async()=>{
  const host = await setup({pending:true})
  host.tick()
  assert.equal(host.listens.length,0)
  host.app.ready()
  host.tick(999)
  assert.equal(host.listens.length,0)
  host.tick(1)
  assert.equal(host.listens.length,1)
  host.change('glasses',true)
  host.tick()
  assert.equal(host.listens.length,1)
  host.listens[0].done(false,'未匹配')
  assert.equal(host.requests.length,0)
})

test('no automatic microphone on argv startup, rapid restart, late display, unknown visibility or cooldown',async()=>{
  for(const opts of [{args:true},{unavailable:true},{phone:true},{glasses:false},{cooldown:true}]) {
    const host = await setup(opts)
    host.tick(11000)
    host.change('phone',false)
    host.change('glasses',true)
    host.tick()
    assert.equal(host.listens.length,0)
    if(opts.unavailable || opts.cooldown) {
      host.app.voice()
      assert.equal(host.listens.length,0)
    }
  }
  const store = new Map()
  await setup({store})
  const restarted = await setup({store})
  restarted.tick()
  assert.equal(restarted.listens.length,0)
})

test('phone appearing at any point or glasses hiding cancels automatic eligibility until a manual click',async()=>{
  for(const [target,value] of [['glasses',false],['phone',true]]) {
    for(const pending of [true,false]) {
      const host=await setup({pending})
      host.change(target,value)
      host.change(target,!value)
      if (pending) host.app.ready()
      host.tick()
      assert.equal(host.listens.length,0)
      host.app.voice()
      assert.equal(host.listens.length,1)
      host.change(target,value)
      host.listens[0].done(true,'')
      assert.equal(host.listens[0].cancelled,true)
      assert.equal(host.requests.length,0)
      host.change(target,!value)
      host.tick()
      assert.equal(host.listens.length,1)
    }
  }
})

test('rechecks snapshots before sending, ignores stale finals and stale replies after navigation',async()=>{
  const host=await setup()
  host.tick()
  host.visible.phone=true
  assert.equal(host.listens[0].allowed(),false)
  host.listens[0].done(true,'')
  assert.equal(host.requests.length,0)
  host.visible.phone=false
  host.app.voice()
  host.listens[0].done(true,'')
  assert.equal(host.requests.length,0)
  host.listens[1].done(true,'')
  await setImmediate()
  const request=host.requests[0]
  host.change('glasses',false)
  assert.equal(request.allowed(),false)
  assert.equal(request.cancelled,true)
  request.done(1,'请核实')
  assert.doesNotMatch(host.app.title,/成功/)
})

test('one submission per launch, no replay on resume, distinguish rehearsal, real and unknown',async()=>{
  for(const code of [1,2,-4,'hidden']) {
    const host=await setup()
    host.tick()
    host.listens[0].done(true,'')
    host.listens[0].done(true,'')
    await setImmediate()
    assert.equal(host.requests.length,1)
    const req=host.requests[0]
    req.progress('committed',code===2?'TEST':'VOICE')
    if(code==='hidden') {
      host.change('phone',true)
      req.done(1,'请核实')
      host.change('phone',false)
    } else req.done(code,'请核实')
    assert.match(host.app.title,code===1?/指令成功/:code===2?/演练成功/:/未知/)
    host.app.voice()
    host.change('glasses',false)
    host.change('glasses',true)
    host.tick()
    assert.equal(host.listens.length,1)
    assert.equal(host.requests.length,1)
  }
})

test('a configured Bluetooth key and pairing retain the original voice command by default',async()=>{
  const h = await setup()
  h.tick()
  assert.equal(h.app.route,'bluetooth')
  assert.equal(h.app.automatic,false)
  assert.equal(h.listens[0].phrase,'开锁')
  assert.equal(h.requests.length,0)
  h.listens[0].done(true,'')
  await setImmediate()
  assert.equal(h.requests[0].automatic,false)
  assert.equal(h.cloud.reads,0)
})

for (const route of ['bluetooth','network']) {
  for (const auto of [true,false]) {
    test(route+' cold start with '+(auto?'automatic':'custom voice')+' submits once on the chosen route',async()=>{
      const h = await setup({prefs:prefs(route,auto),paired:route==='bluetooth'})
      assert.equal(h.app.automatic,auto)
      h.tick(999)
      assert.equal(h.requests.length,0)
      assert.equal(h.listens.length,0)
      h.tick(1)
      if (auto) {
        h.app.voice()
        assert.equal(h.listens.length,0)
      } else {
        assert.equal(h.requests.length,0)
        assert.equal(h.listens[0].phrase,phrase)
        h.listens[0].done(true,'')
        h.listens[0].done(true,'')
      }
      await setImmediate()
      const request = h.requests[0]
      assert.equal(request.route,route)
      assert.equal(request.issued,start+1000)
      assert.equal(request.allowed(),true)
      if (route==='bluetooth') {
        assert.equal(request.expectedPair,bluetooth)
        assert.equal(request.lease.lockId,22)
        assert.equal(request.automatic,auto)
        request.progress('committed',auto?'AUTO':'VOICE')
      } else {
        assert.equal(request.binding,network)
        request.progress()
      }
      request.done(1,'模拟回执')
      assert.equal(h.app.spent,true)
      assert.match(h.app.title,/成功/)
      h.change('glasses',false)
      h.change('glasses',true)
      h.change('phone',true)
      h.change('phone',false)
      h.app.voice()
      h.tick(60000)
      assert.equal(h.requests.length,1)
      assert.equal(h.listens.length,auto?0:1)
    })
  }

  test(route+' automatic mode requires the phone page, persists only for the selected binding, and can be disabled',async()=>{
    const h = await setup({prefs:prefs(route)})
    await h.app.enableAutomatic()
    await h.app.useVoice('换口令')
    await h.app.useNetwork(false)
    await h.app.useBluetooth()
    await h.app.detect({})
    assert.equal(h.cloud.probes.length,0)
    assert.deepEqual({...h.store.get(settings)},prefs(route))
    h.change('phone',true)
    await h.app.enableAutomatic()
    assert.equal(h.app.automatic,true)
    assert.deepEqual({...h.store.get(settings)},prefs(route,true))
    await h.app.useVoice('不要！')
    assert.deepEqual({...h.store.get(settings)},prefs(route,true))
    await h.app.useVoice('新口令')
    assert.deepEqual({...h.store.get(settings)},{...prefs(route),phrase:'新口令'})
    assert.equal(h.app.automatic,false)
    h.change('phone',false)
    h.tick()
    assert.equal(h.requests.length+h.listens.length,0)
  })

  test(route+' suppresses automatic action on fast restart, argv, cooldown, interrupted or delayed visibility',async()=>{
    const config = {prefs:prefs(route,true)}
    for (const flags of [{args:true},{phone:true},{glasses:false},{unavailable:true},{cooldown:true},
      {failWrite:'door.lastLaunch.v1'}]) {
      const h = await setup({...config,...flags})
      h.tick(11000)
      h.change('phone',false)
      h.change('glasses',true)
      h.tick()
      assert.equal(h.requests.length+h.listens.length,0)
    }
    const first = await setup(config)
    const restart = await setup({store:first.store,now:start+9999})
    restart.tick()
    assert.equal(restart.requests.length+restart.listens.length,0)
    for (const [target,value] of [['phone',true],['glasses',false]]) {
      const h = await setup(config)
      h.tick(999)
      h.change(target,value)
      h.change(target,!value)
      h.tick()
      h.app.voice()
      assert.equal(h.requests.length+h.listens.length,0)
    }
  })

  test(route+' invalidates automatic consent on build, binding or route change and during development',async()=>{
    for (const tag of [['f'.repeat(32),route,route==='network'?network:bluetooth],
      [build,route,'old'],[build,route==='network'?'bluetooth':'network',route==='network'?network:bluetooth]]) {
      const h = await setup({prefs:{...prefs(route),autoFor:tag.join('/')}})
      h.tick()
      assert.equal(h.app.automatic,false)
      assert.equal(h.requests.length,0)
      assert.equal(h.store.get(settings).autoFor,'')
    }
    const dev = await setup({prefs:prefs(route,true),build:''})
    dev.tick()
    assert.equal(dev.app.automatic,false)
    assert.equal(dev.requests.length,0)
    if (route==='network') assert.equal(dev.listens.length+dev.cloud.reads,0)
    dev.change('phone',true)
    await dev.app.enableAutomatic()
    await dev.app.detect({})
    await dev.app.useNetwork(false)
    assert.equal(dev.app.automatic,false)
    assert.equal(dev.cloud.probes.length+dev.cloud.reads,0)
  })

  test(route+' disconnect before or after commitment cancels the operation and ignores late replies',async()=>{
    for (const committed of [false,true]) {
      const h = await setup({prefs:prefs(route,true)})
      h.tick()
      await setImmediate()
      const op = h.requests[0]
      if (committed) op.progress('committed','AUTO')
      h.app.stop()
      assert.equal(op.cancelled,true)
      assert.equal(op.allowed(),false)
      op.progress('committed','AUTO')
      op.done(1,'模拟过期回执')
      h.app.watch()
      h.app.ready()
      h.tick()
      assert.equal(h.requests.length,1)
      assert.equal(h.app.spent,committed)
      assert.equal(h.app.pending,route==='network' && committed)
      assert.doesNotMatch(h.app.title,/成功/)
      if (committed) assert.match(h.app.title,/未知/)
    }
  })
}

test('phone-only detection is read-only until saved, and changing routes removes automatic consent',async()=>{
  const h = await setup({prefs:prefs('bluetooth',true),phone:true,glasses:false,saved:null})
  await h.app.detect({})
  assert.equal(h.app.canSave,true)
  assert.equal(h.cloud.seals,0)
  assert.deepEqual({...h.store.get(settings)},prefs('bluetooth',true))
  await h.app.useNetwork(true)
  assert.equal(h.cloud.seals,1)
  assert.equal(h.app.canSave,false)
  assert.deepEqual({...h.store.get(settings)},prefs('network'))
  await h.app.enableAutomatic()
  assert.deepEqual({...h.store.get(settings)},prefs('network',true))
  await h.app.useBluetooth()
  assert.deepEqual({...h.store.get(settings)},prefs('bluetooth'))
  await h.app.useNetwork(false)
  assert.deepEqual({...h.store.get(settings)},prefs('network'))
  assert.equal(h.cloud.probes.length,1)
  await h.app.clearNetwork()
  assert.equal(h.app.usable,false)
  assert.equal(h.cloud.saved,null)
  h.change('phone',false)
  h.change('glasses',true)
  h.tick()
  assert.equal(h.requests.length+h.listens.length,0)
})

test('hiding settings, preview expiration or probe cancellation cannot publish an authorization',async()=>{
  for (const hidden of [false,true]) {
    const h = await setup({phone:true,saved:null})
    await h.app.detect({})
    if (hidden) {
      h.change('phone',false)
      h.change('phone',true)
    } else h.tick(90000)
    assert.equal(h.app.canSave,false)
    await h.app.useNetwork(true)
    assert.equal(h.cloud.seals,0)
  }
  for (const exit of ['stop','hide','timeout']) {
    const hold = Promise.withResolvers()
    const h = await setup({phone:true,saved:null,probe:()=>hold.promise})
    const probing = h.app.detect({})
    if (exit==='stop') h.app.stop()
    else if (exit==='hide') h.change('phone',false)
    else h.tick(30000)
    assert.equal(h.cloud.probes[0].aborted,true)
    hold.resolve({alias:'PRIVATE',expiresAt:start+60000})
    await probing
    assert.equal(h.app.canSave,false)
    assert.equal(h.cloud.seals,0)
    assert.equal(h.app.phase,'idle')
    assert.doesNotMatch(h.app.title+h.app.detail,/PRIVATE/)
  }
})

test('missing or expired network authorization, malformed preferences or absent pairing never select a fallback',async()=>{
  for (const opts of [
    {prefs:prefs('bluetooth',true),paired:false},
    {prefs:prefs('network',true),saved:null},
    {prefs:prefs('network',true),saved:{binding:network,grant:{expiresAt:start}}},
    {prefs:{...prefs('network',true),phrase:'1234'}},
    {prefs:{...prefs('bluetooth',true),route:'invalid'}},
  ]) {
    const h = await setup(opts)
    h.tick()
    h.app.voice()
    assert.equal(h.app.usable,false)
    assert.equal(h.requests.length+h.listens.length,0)
  }
})

test('uncertain network receipt requires an explicit phone acknowledgement and disables automatic resubmission',async()=>{
  const h = await setup({prefs:prefs('network',true)})
  h.tick()
  h.requests[0].progress()
  h.cloud.pending = true
  h.requests[0].done(-4,'请核实')
  assert.equal(h.app.pending,true)
  assert.equal(h.app.usable,false)
  const next = await setup({store:h.store,receipt:true,now:start+60000})
  next.tick()
  next.app.voice()
  await next.app.confirmChecked()
  assert.equal(next.cloud.acks,0)
  assert.equal(next.requests.length+next.listens.length,0)
  next.change('phone',true)
  await next.app.confirmChecked()
  assert.equal(next.cloud.acks,1)
  assert.equal(next.app.pending,false)
  assert.equal(next.app.automatic,false)
  assert.deepEqual({...next.store.get(settings)},prefs('network'))
  next.change('phone',false)
  next.tick()
  assert.equal(next.requests.length+next.listens.length,0)
})

test('a pending receipt blocks Bluetooth as well, including after changing routes or an incomplete acknowledgement',async()=>{
  for (const route of ['network','bluetooth']) {
    for (const busy of [true,false]) {
      const h = await setup({prefs:prefs(route,true),receipt:true,busy})
      h.tick()
      assert.equal(h.app.pending,true)
      h.change('phone',true)
      if (route==='network') await h.app.useBluetooth()
      await h.app.enableAutomatic()
      assert.equal(h.app.automatic,false)
      assert.equal(h.app.usable,false)
      h.change('phone',false)
      h.app.voice()
      assert.equal(h.requests.length+h.listens.length,0)
      h.change('phone',true)
      await h.app.confirmChecked()
      assert.equal(h.app.pending,busy)
      assert.equal(h.app.usable,!busy)
      assert.deepEqual({...h.store.get(settings)},prefs('bluetooth'))
      h.change('phone',false)
      h.tick()
      assert.equal(h.requests.length+h.listens.length,0)
    }
  }
})

test('reselecting an expired network grant clears the binding and automatic consent',async()=>{
  const h = await setup({prefs:prefs('network',true),phone:true})
  assert.equal(h.app.automatic,true)
  h.tick(600000)
  await h.app.useNetwork(false)
  await h.app.enableAutomatic()
  assert.equal(h.app.usable,false)
  assert.equal(h.app.automatic,false)
  assert.equal(h.app.networkLabel,'')
  assert.deepEqual({...h.store.get(settings)},prefs('network'))
  h.change('phone',false)
  h.app.voice()
  assert.equal(h.requests.length+h.listens.length,0)
})

test('a paired phone alone is insufficient, and new BLE enrollment invalidates automatic consent',async()=>{
  for (const opts of [{noKey:true},{bleId:'f'.repeat(48)}]) {
    const h = await setup({prefs:prefs('bluetooth',true), ...opts})
    h.tick()
    await setImmediate()
    assert.equal(h.app.automatic,false)
    assert.equal(h.app.usable,!opts.noKey)
    assert.equal(h.store.get(settings).autoFor,'')
    assert.equal(h.requests.length,0)
    if (opts.noKey) assert.equal(h.listens.length,0)
  }
})

test('a late key refresh cannot open the door after leaving, crossing deadline, or changing lock',async()=>{
  for (const reason of ['hidden','stopped','deadline','changed','expired','denied']) {
    const hold = Promise.withResolvers()
    let signal, lease
    const h = await setup({prefs:prefs('bluetooth',true),resolve:(s,info)=>{
      signal=s
      lease={...info}
      return hold.promise
    }})
    h.tick()
    assert.equal(h.app.phase,'request')
    if (reason==='hidden') h.change('glasses',false)
    if (reason==='stopped') h.app.stop()
    if (reason==='deadline') h.tick(12000)
    if (reason==='changed') lease.mac='22:33:44:55:66:77'
    if (reason==='expired') lease.expiresAt=start
    if (reason==='denied') hold.reject(new Error('PRIVATE_SDK_TRACE'))
    else hold.resolve(lease)
    await setImmediate()
    if (['hidden','stopped','deadline'].includes(reason)) assert.equal(signal.aborted,true)
    assert.equal(h.requests.length,0,reason)
    assert.equal(h.app.phase,'idle')
    assert.doesNotMatch(h.app.title+h.app.detail,/PRIVATE/)
  }
})
