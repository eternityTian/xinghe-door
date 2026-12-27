import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import * as crypto from 'node:crypto'
import * as chacha from '@noble/ciphers/chacha.js'
import ts from 'typescript'

// Canned CN responses and memory-only fake storage. No real network, BLE, files or credentials.
const compile = name => ts.transpileModule(readFileSync(new URL('../src/'+name+'.ts',import.meta.url),'utf8'),{
  compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022},
}).outputText
const codes = {cloud:compile('cloud'),ble:compile('ble'),vault:compile('vault')}
const now = 1750000000000, hour = 3600000, day = 24*hour
const token = '/oauth2/token', keys = '/v3/key/list'
const form = {alias:'模拟测试锁',clientId:'PRIVATE_id',clientSecret:'PRIVATE_secret',
  username:'dummy@example.test',password:'PRIVATE_password'}
const auth = {access_token:'PRIVATE_access',expires_in:30*86400,refresh_token:'PRIVATE_refresh'}
const row = {lockAlias:form.alias,lockMac:'aa:bB:CC:dD:01:22',lockId:42,keyId:'73',
  userType:'110302',keyRight:1,keyStatus:'110401',startDate:now-1,endDate:now+10*day,
  lockData:'PRIVATE_data',remoteEnable:2,noKeyPwd:'PRIVATE_owner'}
const page = (...list)=>({pageNo:1,pageSize:20,pages:1,total:list.length,list})
const offline = ()=>{ throw new Error('PRIVATE_error') }
const initial = ()=>({now,disk:new Map(),storage:new Map()})

function host(state=initial()) {
  const replies = [], calls = [], logs = [], faults = new Set()
  const check = method=>{ if (faults.has(method)) offline() }
  const controller = new AbortController()
  const sdk = {
    crypto,Buffer,TextEncoder,TextDecoder,
    async fetch(url,options) {
      calls.push([url, options.method, options.redirect, Object.fromEntries(new URLSearchParams(options.body))])
      const reply = replies.shift()
      if (typeof reply === 'function') return reply(options.signal)
      return reply instanceof Response ? reply : Response.json(reply)
    },
    storage:{
      async get(key){check('get');return state.storage.get(key)??null},
      async set(key,value){check('set');state.storage.set(key,value)},
      async remove(key){check('remove');state.storage.delete(key)},
    },
    files:{promises:{
      async rm(key){check('rm');state.disk.delete(key)},
      async readFile(key){check('read');return Buffer.from(state.disk.get(key))},
      async writeFileAtomic(key,bytes){check('write');state.disk.set(key,Buffer.from(bytes))},
    }},
  }
  const modules = {rapp:sdk,'@noble/ciphers/chacha.js':chacha}
  const log = (...args)=>logs.push(args)
  for (const [name,code] of Object.entries(codes)) {
    const exports = modules['./'+name] = {}
    runInNewContext(code,{exports,require:k=>modules[k],TextDecoder,URLSearchParams,
      AbortController,setTimeout:state.timer??setTimeout,clearTimeout,Date:{now:()=>state.now},
      console:{log,info:log,debug:log,warn:log,error:log}})
  }
  const api=modules['./ble'], cloud=modules['./cloud']
  return {
    state,api,cloud,controller,faults,replies,calls,vault:modules['./vault'],
    enroll:()=>api.checkBle(form,controller.signal),
    async save(key=row,login=auth) {
      replies.push(login,page(key))
      return api.saveBle(await this.enroll())
    },
    resolve:(info,force=false)=>api.resolveBle(info.binding,controller.signal,force),
    async rejects(promise,pattern=/[\u4e00-\u9fff]/) {
      await assert.rejects(promise,error=>{
        assert.equal(cloud.safeMessage(error),error.message)
        assert.match(error.message,pattern)
        assert.doesNotMatch(String(error),/PRIVATE|dummy|模拟测试锁/)
        return true
      })
    },
    verify(...paths) {
      assert.deepEqual(calls.map(c=>c.slice(0,3)),paths.map(path=>['https://cnapi.ttlock.com'+path,'POST','error']))
      assert.equal(logs.length,0)
      assert.equal(replies.length,0)
    },
  }
}

test('BLE login accepts the one exact delegated key without gateway, remote permission or implicit save',async()=>{
  const h=host()
  const first={pageNo:1,pages:2,total:2,pageSize:1}
  h.replies.push(auth,{...first,list:[{...row,keyId:72,lockAlias:form.alias+'2'}]},
    {...first,pageNo:2,list:[row]})
  const checked=await h.enroll()
  assert.deepEqual({...checked.lease},{alias:form.alias,mac:row.lockMac.toUpperCase(),lockId:42,keyId:73,
    start:row.startDate,end:row.endDate,issued:now,expiresAt:now+day,lockData:row.lockData})
  assert.equal(h.state.disk.size+h.state.storage.size,0)
  assert.doesNotMatch(JSON.stringify(checked),/PRIVATE_(secret|password|refresh|owner)|dummy/)
  await h.rejects(h.api.saveBle({...checked,password:form.password}))
  const saved=await h.api.saveBle(checked)
  assert.match(saved.binding,/^[a-f0-9]{48}$/)
  assert.deepEqual({...saved},{binding:saved.binding,alias:form.alias,mac:'AA:BB:CC:DD:01:22',
    end:row.endDate,expiresAt:now+day})
  await h.rejects(h.api.saveBle(checked))
  const reopened=host(h.state)
  assert.deepEqual({...await reopened.api.readBle()},{...saved})
  assert.deepEqual({...await reopened.resolve(saved)},{...checked.lease})
  h.verify(token,keys,keys)
  reopened.verify()
})

test('reject ambiguity, irregular keys, invalid dates, roles, MAC, identifiers or lockData',async()=>{
  for (const bad of [{lockAlias:form.alias+' '},{userType:'110301'},{keyStatus:'110405'},{keyRight:0},
    {keyType:4},{weekDays:[1]},{cycles:[]},{startDate:0,endDate:0},{endDate:1},{endDate:now},
    {startDate:now+1},{endDate:253402272000000},{lockMac:'invalid'},{lockMac:'ff:ff:ff:ff:ff:ff'},
    {lockMac:'00:00:00:00:00:00'},{lockId:0},{keyId:2147483648},{lockData:null},{lockData:' '},
    {lockData:'A'.repeat(65537)},{lockData:'钥'.repeat(21846)}]) {
    const h=host()
    await h.rejects(h.save({...row,...bad}))
    assert.equal(await h.api.readBle(),null)
    h.verify(token,keys)
  }
  const h=host()
  h.replies.push(auth,page(row,{...row,keyId:99}))
  await h.rejects(h.enroll(),/同名/)
  h.verify(token,keys)
})

test('64 KiB raw lease fits the storage group; neither vault can read or clear the other',async()=>{
  const h=host()
  const net={clientId:'mock',accessToken:'mock',alias:'网络',lockId:8,keyId:9,expiresAt:now+day}
  const network=await h.vault.sealGrant(net)
  assert.equal(await h.api.readBle(),null)
  const lockData='PRIVATE_ble'+'\n'.repeat(65536-11)
  const info=await h.save({...row,lockData})
  const stored=JSON.stringify([...h.state.storage])
  assert.ok(Buffer.byteLength(stored)<128*1024)
  assert.doesNotMatch(stored,/PRIVATE|模拟测试锁|dummy|AA:BB/)
  assert.equal(h.state.disk.size,2)
  const blob=h.state.storage.get('door.ble.sealed.v1')
  const slot='door.ble.sealed.v1'
  const key=h.state.disk.get('/data/door-ble-v1.key')
  const box=chacha.xchacha20poly1305(key,Buffer.from(blob.slice(0,48),'hex'),Buffer.from(slot))
  const plain=Buffer.from(box.decrypt(Buffer.from(blob.slice(49),'base64'))).toString()
  assert.doesNotMatch(plain,/PRIVATE_(secret|password|refresh|owner)|dummy|password|refresh_token|clientSecret/)
  assert.equal((await host(h.state).resolve(info)).lockData,lockData)
  await h.api.clearBle()
  assert.equal((await h.vault.readGrant()).binding,network)
  assert.equal(h.state.disk.size,1)
  h.verify(token,keys)
})

test('automatic renewal at four hours and force sync rotate the encrypted lease, preserving binding and shortening cap',async()=>{
  const h=host()
  const saved=await h.save()
  h.state.now+=4*hour-1
  await h.resolve(saved)
  h.verify(token,keys)
  h.state.now++
  const first=[...h.state.disk.values()][0]
  h.replies.push(page({...row,lockData:'PRIVATE_new'}))
  const fresh=await h.resolve(saved)
  assert.equal(fresh.issued,h.state.now)
  assert.equal(fresh.expiresAt,h.state.now+day)
  assert.equal(fresh.lockData,'PRIVATE_new')
  assert.notDeepEqual(first,[...h.state.disk.values()][0])
  assert.equal((await h.api.readBle()).binding,saved.binding)
  const end=h.state.now+hour
  h.replies.push(page({...row,endDate:end}))
  assert.equal((await h.resolve(saved,true)).expiresAt,end)
  assert.equal((await h.api.readBle()).end,end)
  h.replies.push(page(row))
  await h.rejects(h.resolve(saved,true))
  assert.equal(await h.api.readBle(),null)
  for(const [, , ,fields] of h.calls.slice(1)) {
    assert.equal(fields.accessToken,auth.access_token)
    assert.equal(fields.lockAlias,form.alias)
    assert.deepEqual(Object.keys(fields).sort(),['accessToken','clientId','date','lockAlias','pageNo','pageSize'])
  }
  h.verify(token,keys,keys,keys,keys)
})

test('only a temporary outage permits automatic offline use, never after the original cache deadline',async()=>{
  const h=host()
  const saved=await h.save()
  h.state.now+=4*hour
  h.replies.push(offline,offline,new Response('PRIVATE_error',{status:503}),offline,page(row))
  await h.rejects(h.resolve(saved,true))
  assert.equal((await h.resolve(saved)).issued,now)
  h.state.now=now+day-1
  assert.equal((await h.resolve(saved)).expiresAt,now+day)
  h.state.now++
  await h.rejects(h.resolve(saved),/过期/)
  assert.equal((await h.api.readBle()).binding,saved.binding)
  assert.equal((await h.resolve(saved)).issued,now+day)
  h.verify(token,keys,keys,keys,keys,keys,keys)
})

test('a stalled refresh may use a live lease but an explicit caller abort cannot',async()=>{
  for (const userAbort of [false,true]) {
    const state=initial()
    let timeout
    state.timer=fn=>{timeout=fn}
    const h=host(state)
    const saved=await h.save()
    state.now+=4*hour
    const started=Promise.withResolvers()
    h.replies.push(signal=>new Promise((_,reject)=>{
      signal.addEventListener('abort',()=>reject(Error('PRIVATE_timeout')))
      started.resolve()
    }))
    const pending=h.resolve(saved)
    await started.promise
    if (userAbort) {
      h.controller.abort('PRIVATE_abort')
      await h.rejects(pending,/取消/)
    } else {
      state.now+=4000
      timeout()
      assert.equal((await pending).issued,now)
    }
    h.verify(token,keys,keys)
  }
})

test('explicit revocation or replacement invalidates the old cache, even when forced early',async()=>{
  for (const response of [page(),page({...row,keyId:23}),page({...row,lockId:45}),
    page({...row,lockMac:'02:02:02:02:02:02'}),page({...row,keyStatus:110405}),
    page({...row,keyRight:0}),page({...row,keyType:4}),{errcode:-2018},{errcode:-2025},
    {errcode:10004},new Response('PRIVATE_error',{status:401})]) {
    const h=host()
    const saved=await h.save()
    h.replies.push(response)
    await h.rejects(h.resolve(saved,true))
    await h.rejects(h.resolve(saved))
    assert.equal(await host(h.state).api.readBle(),null)
    h.verify(token,keys,keys)
  }
})

test('expired token, original expiry and backward clocks fail closed across restarts',async()=>{
  for (const change of ['token','end','clock']) {
    const h=host()
    const saved=await h.save(change==='end'?{...row,endDate:now+hour}:row,
      change==='token'?{...auth,expires_in:3600}:auth)
    if(change==='clock') {
      h.state.now+=hour
      await h.resolve(saved)
      h.state.now--
    } else {
      assert.equal(saved.expiresAt,now+hour)
      h.state.now+=hour
    }
    const restarted=host(h.state)
    await restarted.rejects(restarted.resolve(saved),change==='clock'?/回拨/:/登录/)
    assert.equal(await host(h.state).api.readBle(),null)
    restarted.verify()
  }
})

test('abort, malformed response and re-enrollment never fall back to a different lock',async()=>{
  const h=host()
  const old=await h.save()
  const saved=await h.save({...row,lockId:43})
  assert.notEqual(old.binding,saved.binding)
  await h.rejects(h.resolve(old))
  h.state.now+=4*hour
  h.replies.push({pageNo:1,list:[]},()=>{h.controller.abort('PRIVATE_reason');offline()})
  await h.rejects(h.resolve(saved))
  await h.rejects(h.resolve(saved),/取消/)
  h.verify(token,keys,token,keys,keys,keys)
})

test('clear supersedes an in-flight renewal and a late response cannot recreate a deleted key',async()=>{
  const h=host()
  const saved=await h.save()
  const started=Promise.withResolvers(),reply=Promise.withResolvers()
  h.replies.push(()=>{started.resolve();return reply.promise})
  const refreshing=h.resolve(saved,true)
  await started.promise
  await h.api.clearBle()
  reply.resolve(Response.json(page(row)))
  await h.rejects(refreshing)
  assert.equal(await host(h.state).api.readBle(),null)
  h.verify(token,keys,keys)
})

test('tampering and failed replacement or deletion do not expose or silently reuse the old key',async()=>{
  for (const failure of ['swap','write','set','rm']) {
    const h=host()
    const first=await h.save()
    if(failure==='swap') {
      const slot='door.ble.sealed.v1',blob=h.state.storage.get(slot)
      h.state.storage.set(slot,'f'.repeat(48)+blob.slice(48))
    } else {
      h.faults.add(failure)
      if(failure==='rm') await h.rejects(h.api.clearBle())
      else await h.rejects(h.save())
    }
    h.faults.clear()
    await h.rejects(h.resolve(first))
    assert.equal(await host(h.state).api.readBle(),null)
  }
})
