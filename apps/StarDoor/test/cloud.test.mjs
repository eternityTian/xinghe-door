import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import ts from 'typescript'

const code = ts.transpileModule(readFileSync(new URL('../src/cloud.ts', import.meta.url), 'utf8'), {
  compilerOptions:{module:ts.ModuleKind.CommonJS, target:ts.ScriptTarget.ES2022},
}).outputText
const time = 1750000000000
const form = {clientId:'test-id', clientSecret:'PRIVATE_secret&+', username:'130'+'0'.repeat(8),
  password:' PRIVATE_密码+% ', alias:'测试 & 1'}
const login = {access_token:'PRIVATE_access+/', expires_in:3600, refresh_token:'PRIVATE_refresh'}
const key = {lockId:314, keyId:159, lockAlias:form.alias, keyStatus:'110401', userType:'110302',
  keyRight:1, remoteEnable:1, startDate:time, endDate:time+90000, noKeyPwd:'PRIVATE_owner',
  lockData:'PRIVATE_bluetooth', electricQuantity:86}
const grant = {clientId:form.clientId, accessToken:login.access_token, expiresAt:key.endDate,
  lockId:key.lockId, keyId:key.keyId, alias:form.alias}
const online = {electricQuantity:0}
const page = (...list) => ({pageNo:1,pageSize:20,pages:1,total:list.length,list})
const root = 'https://cnapi.ttlock.com'
const token = '/oauth2/token', keys = '/v3/key/list', probe = '/v3/lock/queryElectricQuantity'

// The isolated VM only sees a canned-response transport. It has no global Fetch or storage.
function host(...replies) {
  const api = {}, calls = [], logs = []
  const controller = new AbortController()
  let now = time
  async function fetch(input, options) {
    const url = new URL(input)
    calls.push({url,options,fields:Object.fromEntries(
      options.body === undefined ? url.searchParams : new URLSearchParams(options.body))})
    const reply = replies.shift()
    if (typeof reply === 'function') return reply({controller, setTime:t => { now = t }})
    return reply instanceof Response ? reply : Response.json(reply)
  }
  const log = (...args) => logs.push(args)
  runInNewContext(code, {
    exports:api, Date:{now:() => now}, URLSearchParams, TextDecoder,
    console:{log,debug:log,error:log,warn:log,info:log},
    require(name) { assert.equal(name,'rapp'); return {crypto:{createHash},fetch} },
  })
  return {
    api, calls, controller,
    probe:(input = form) => api.probe(input,controller.signal),
    recheck:(input = grant) => api.recheck(input,controller.signal),
    async rejects(promise, expected = /[\u4e00-\u9fff]/) {
      await assert.rejects(promise, error => {
        assert.equal(api.safeMessage(error),error.message)
        assert.match(error.message,expected)
        assert.doesNotMatch(String(error),/PRIVATE|accessToken|https:|测试 & 1/)
        return true
      })
    },
    check(paths) {
      assert.deepEqual(calls.map(c => c.url.pathname),paths)
      assert.deepEqual(logs,[])
      for (const {url,options} of calls) {
        assert.equal(url.origin,root)
        assert.equal(options.signal,controller.signal)
        assert.equal(options.redirect,'error')
        assert.equal(options.cache,'no-store')
        assert.equal(options.credentials,'omit')
        if (url.pathname === probe) {
          assert.equal(options.method,'GET')
          assert.equal(options.body,undefined)
        } else {
          assert.equal(options.method,'POST')
          assert.equal(url.search,'')
          assert.equal(options.headers['Content-Type'],'application/x-www-form-urlencoded')
        }
      }
    },
  }
}

test('read-only probe normalizes the CN account, hashes UTF-8 exactly and returns only the grant', async () => {
  for (const username of [form.username,'86'+form.username,'+86 '+form.username,
    '（＋８６）１３０ ００００－００００','+86\u200b130‑0000-0000','demo+alias@example.org']) {
    const h = host(login,page(key),online)
    const result = await h.probe({...form,username})
    assert.deepEqual({...result},grant)
    assert.ok(h.api.validGrant(result))
    h.check([token,keys,probe])
    assert.deepEqual(h.calls[0].fields,{clientId:form.clientId,clientSecret:form.clientSecret,
      username:username.includes('@') ? username : '+86'+form.username,
      password:createHash('md5').update(form.password,'utf8').digest('hex')})
    const common = {clientId:grant.clientId,accessToken:grant.accessToken,date:String(time)}
    assert.deepEqual(h.calls[1].fields,{...common,lockAlias:form.alias,pageNo:'1',pageSize:'20'})
    assert.deepEqual(h.calls[2].fields,{...common,lockId:String(key.lockId)})
  }
})

test('permanent owner and timed delegated admin accept numeric strings and cap expiry at token TTL', async () => {
  for (const fields of [{userType:110301,keyRight:0,startDate:0,endDate:0},
    {keyId:'159',lockId:'314',keyRight:'1',remoteEnable:'1',keyType:'0',keyStatus:110401}]) {
    const h = host({...login, expires_in:'10'},page({...key,...fields}),{electricQuantity:100})
    assert.deepEqual({...await h.probe()},{...grant,expiresAt:time+10000})
    h.check([token,keys,probe])
  }
})

test('malformed login input makes no request and invalid OAuth payload cannot reach the lock', async () => {
  for (const fields of [{alias:' '},{alias:form.alias+' '},{username:'12345'},{username:'illegal@'},
    {username:'+86+86'+form.username},{username:'120'+'0'.repeat(8)},{clientId:''},{password:''},{clientSecret:' '}]) {
    const h = host()
    await h.rejects(h.probe({...form,...fields}))
    h.check([])
  }
  for (const fields of [{access_token:null},{expires_in:'1.5'},{expires_in:0},
    {expires_in:1e20},{error:'PRIVATE_api'},{errcode:true}]) {
    const h = host({...login,...fields})
    await h.rejects(h.probe())
    h.check([token])
  }
})

test('require normal key status, remote right and current, non-recurring authorization', async () => {
  for (const fields of [{keyStatus:110402},{keyStatus:110405},{keyStatus:110408},{keyStatus:110410},
    {userType:110303},{keyRight:0},{remoteEnable:0},{remoteEnable:2},{remoteEnable:true},
    {remoteEnable:undefined},{startDate:time+1},{endDate:time},{startDate:0,endDate:0},
    {endDate:1},{keyType:4},{weekDays:[1]},{lockId:0},{keyId:-1},{lockId:1.5}]) {
    const h = host(login,page({...key,...fields}),online)
    await h.rejects(h.probe())
    h.check([token,keys])
  }
})

test('fuzzy matches never select a lock; check every page for duplicates and inconsistencies', async () => {
  const other = {...key,lockAlias:form.alias+'a',keyId:160}
  const first = {...page(key),pageSize:1,pages:2,total:2}
  const second = {...first,pageNo:2,list:[other]}
  const h = host(login,first,second,online)
  assert.deepEqual({...await h.probe()},grant)
  h.check([token,keys,keys,probe])
  assert.equal(h.calls[2].fields.pageNo,'2')
  for (const pages of [[page()],[page(other)],[page(key,{...other,lockAlias:form.alias})],
    [first,{...second,list:[{...other,lockAlias:form.alias}]}],[first,{...second,list:[key]}],
    [first,{...second,total:1}],[first,first],[first,{...second,list:[]}],[{...first,pages:101}]]) {
    const refused = host(login,...pages,online)
    await refused.rejects(refused.probe())
    refused.check([token,...pages.map(() => keys)])
  }
})

test('cached list battery does not bypass the gateway or Wi-Fi probe', async () => {
  for (const value of [undefined, null, -1, 101, 80.5, false, '85']) {
    const h = host(login,page(key),{electricQuantity:value})
    await h.rejects(h.probe(),/联网/)
    h.check([token,keys,probe])
  }
  const h = host(login,page(key),{errcode:'-2012',errmsg:'PRIVATE_detail',electricQuantity:45})
  await h.rejects(h.probe(),/网关.*-2012/)
  h.check([token,keys,probe])
})

test('recheck uses only key list, binding the same lock, key and alias with live rights', async () => {
  const h = host(page(key))
  assert.equal(await h.recheck(),undefined)
  h.check([keys])
  for (const fields of [{lockId:key.lockId+1},{keyId:key.keyId+1},{lockAlias:form.alias+'2'},
    {keyStatus:'110405'},{keyRight:0},{remoteEnable:2},{endDate:time},{endDate:time+1000}]) {
    const refused = host(page({...key,...fields}))
    await refused.rejects(refused.recheck())
    refused.check([keys])
  }
  const changed = {...grant}
  const switched = host(() => {
    changed.lockId++
    return Response.json(page(key))
  })
  await switched.rejects(switched.recheck(changed))
  switched.check([keys])
})

test('expired, malformed or extended grants cannot make a request', async () => {
  for (const input of [null, [], {}, {...grant,accessToken:''},{...grant,clientId:42},
    {...grant,keyId:'159'},{...grant,lockId:0},{...grant,alias:' '},{...grant,expiresAt:time},
    {...grant,expiresAt:NaN},{...grant,password:'PRIVATE_secret'}]) {
    const h = host()
    assert.equal(h.api.validGrant(input),false)
    await h.rejects(h.recheck(input))
    h.check([])
  }
})

test('provider and transport errors never relay sensitive details, even for a failed GET', async () => {
  for (const reply of [new Response('PRIVATE_invalid_json'),
    Response.json(online,{status:503}),Response.json({...online,error:'PRIVATE_detail'}),
    new Response('x'.repeat(2*1024*1024+1)),
    {errcode:'PRIVATE_text'}, {errcode:99998,description:'PRIVATE_detail'},
    () => { throw Error('https://example.invalid/?accessToken=PRIVATE_access') }]) {
    const h = host(login,page(key),reply)
    await h.rejects(h.probe())
    h.check([token,keys,probe])
    assert.doesNotMatch(h.api.safeMessage(Error('PRIVATE_fault')),/PRIVATE/)
  }
  const h = host(Response.json({errcode:10007,errmsg:'PRIVATE_account'},{status:401}))
  await h.rejects(h.probe(),/账号.*10007/)
  h.check([token])
})

test('only explicit token denials qualify for in-memory sign-in retry',async()=>{
  for (const response of [new Response(null,{status:403}),
    Response.json({error:'invalid_grant',error_description:'PRIVATE_reason'},{status:400})]) {
    const h=host(response)
    await assert.rejects(h.probe(),h.api.LoginRejected)
    h.check([token])
  }
  for (const replies of [[Response.json({errcode:10007},{status:503})],
    [Response.json({errcode:10001},{status:429})],[{error:'PRIVATE_unknown'}],
    [login,{errcode:10007}],[login,page(key),new Response(null,{status:401})]]) {
    const h=host(...replies)
    await assert.rejects(h.probe(),error=>error instanceof h.api.Problem && !(error instanceof h.api.LoginRejected))
    h.check([token,keys,probe].slice(0,replies.length))
  }
})

test('cancellation and expiry during a response cannot return a grant or start another step', async () => {
  const aborted = host()
  aborted.controller.abort('PRIVATE_reason')
  await aborted.rejects(aborted.probe(),/取消/)
  aborted.check([])
  const h = host(login,({controller}) => {
    controller.abort(Error('PRIVATE_abort'))
    return Response.json(page(key))
  })
  await h.rejects(h.probe(),/取消/)
  h.check([token,keys])
  const late = host(login,page(key),({setTime}) => {
    setTime(key.endDate)
    return Response.json(online)
  })
  await late.rejects(late.probe(),/过期/)
  late.check([token,keys,probe])
})
