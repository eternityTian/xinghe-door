// Exercise the application through the real scene builders. This VM has a fake
// host, in-memory files, synthetic key list, and no network, BLE or microphone.
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import * as crypto from 'node:crypto'
import { setImmediate as flush } from 'node:timers/promises'
import assert from 'node:assert/strict'
import test from 'node:test'
import * as chacha from '@noble/ciphers/chacha.js'
import * as aes from '@noble/ciphers/aes.js'
import ts from 'typescript'

const shared = () => ({db:new Map(), disk:new Map(), now:1760000000000, calls:[], writes:[]})
const form = {'锁别名':'合成测试锁','手机号':'dummy@example.test','登录密码':'PRIVATE_fake_pwd',
  clientId:'PRIVATE_id',clientSecret:'PRIVATE_secret'}
const network = '网络   ·   远程开锁'

async function launch(env, phone) {
  const timers = new Set()
  const scenes = {}
  const watchers = new Set()
  const state = v => ({get:()=>v,set:x=>{v=x}})
  const view = (props,children=[]) => ({
    props, children, style(styles){this.styles=styles;return this}, design(){return this},
    onEvent(k,fn){ this[k]=fn; return this }, onClick(fn){this.click=fn;return this},
  })
  function nav({initialRoute}) {
    let key=0
    const stack=[{name:initialRoute,key}]
    return {
      push(name) { stack.push({name,key:++key}); this.paint() },
      pop() { if(stack.length<2) return false; stack.pop(); this.paint(); return true },
      current(){return stack.at(-1)},
    }
  }
  const fake = {
    Buffer, crypto, TextEncoder, TextDecoder, AbortController, state,
    Button:view, Text:view, TextField:view, Space:view, Scroll:view, Column:view, Row:view,
    Color:{argb:i=>i}, Dimension:{percent:i=>i}, navigationController:nav,
    Navigation({controller},routes){
      const root=view({})
      root.back=()=>controller.pop()
      controller.paint=()=>{root.children=[routes[controller.current().name]()];root.change?.()}
      controller.paint()
      return root
    },
    UIScene:class {container={registerSceneCleanup(){}}},
    appContext:{
      isSceneVisible:t=>t==='phone'?phone:true,
      onSceneVisibilityChanged(fn) { watchers.add(fn); return ()=>watchers.delete(fn) },
      async runScene(Scene,{on}){const s=new Scene();s.onCreate();scenes[on]=s.buildContent()},
    },
    files:{promises:{
      async writeFileAtomic(k,v){env.writes.push(k);env.disk.set(k,Buffer.from(v))},
      async readFile(k){return Buffer.from(env.disk.get(k))},
      async rm(k){env.disk.delete(k)},
    }},
    storage:{
      async get(k){return env.db.get(k)??null},
      async set(k,v){
        if (env.failWrite===k) throw new Error('simulated write failure')
        env.writes.push(k);env.db.set(k,structuredClone(v))
      },
      async remove(k){env.db.delete(k)},
    },
    async fetch(url,options) {
      const path=new URL(url).pathname
      env.calls.push(path)
      if(path==='/oauth2/token' && env.login) return env.login()
      const rows={
        '/oauth2/token':{access_token:'PRIVATE_fake_token',expires_in:3600},
        '/v3/key/list':{list:[{keyId:15,lockId:222,lockAlias:'合成测试锁',remoteEnable:1,
          keyStatus:'110401',keyRight:1,userType:'110302',startDate:1,endDate:1900000000000,
          lockMac:'01:23:45:67:89:AB',lockData:'PRIVATE_fake_lockdata', ...env.key}],
          pageNo:1,total:1,pageSize:20,pages:1},
        '/v3/lock/queryElectricQuantity':env.gateway ?? {electricQuantity:45},
        '/v3/lock/unlock':{errcode:0},
      }
      if(path==='/v3/lock/unlock') env.post = Object.fromEntries(new URLSearchParams(options.body))
      return Response.json(rows[path])
    },
  }
  const modules={'@noble/ciphers/chacha.js':chacha,'@noble/ciphers/aes.js':aes, rapp:fake,'./build-id':{AUTO_BUILD_ID:'f'.repeat(32)}}
  const context={
    Date:class extends Date { static now(){return env.now} }, URLSearchParams, AbortController, TextDecoder,
    setTimeout(fn,ms) {const t={fn,at:env.now+ms};timers.add(t);return t},
    clearTimeout(t) {timers.delete(t)},
    require(name){
      if (name in modules) return modules[name]
      assert.match(name,/^\.\/[a-z]+$/)
      const code=ts.transpileModule(readFileSync(new URL('../src/'+name+'.ts',import.meta.url),'utf8'),{
        compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022},
      }).outputText
      const exports=modules[name]={}
      runInNewContext(code, {...context,exports})
      return exports
    },
  }
  await context.require('./main').main([])
  function elements(root){
    return [root,...root.children.flatMap(elements)]
  }
  const value=v=>v?.get?.()??v
  function field(label) {
    const node=elements(scenes.phone).find(n=>n.props.placeholder?.includes(label))
    assert.ok(node,label)
    return node
  }
  return {
    session:modules['./session'].session,
    back:()=>scenes.phone.back(),
    phonePage:()=>scenes.phone.children[0],
    glassesPage:()=>scenes.glasses,
    screen:()=>elements(scenes.phone).map(n=>value(n.props.str)??value(n.props.label)).filter(Boolean),
    async click(label){
      const el=elements(scenes.phone).find(n=>n.click && (value(n.props.label)===label ||
        n.children.some(child=>value(child.props.str)===label)))
      assert.ok(el,label)
      assert.notEqual(value(el.props.disabled??el.styles?.disabled),true,label)
      if (el.children.length) assert.equal(el.children[0].styles.textColor,0x182a42)
      el.click()
      await flush()
    },
    input(label,text){
      const node=field(label)
      node.props.bind.set(text)
      node.textChange?.({text})
    },
    read(label){return field(label).props.bind.get()},
    masked(label){return !!field(label).props.obscureText},
    phoneVisible(visible) {
      phone=visible
      for (const notify of watchers) notify({target:'phone',visible})
    },
    // Model a suspended Android process. No timer runs until the next explicit tick.
    suspend(ms) { env.now+=ms },
    async tick(ms) {
      env.now+=ms
      for(const t of timers) if (t.at<=env.now) {timers.delete(t);t.fn()}
      await flush()
    },
  }
}

function fill(ui, entries=form) {
  for(const [label,value] of Object.entries(entries)) ui.input(label,value)
}

function expectForm(ui, expected={}) {
  for (const label of Object.keys(form)) assert.equal(ui.read(label),expected[label]??'',label)
}

function expectNoSideEffects(e) {
  assert.deepEqual(e.calls,[])
  assert.deepEqual(e.writes,[])
  assert.equal(e.disk.size,0)
  assert.equal(e.db.size,0)
}

test('iO HUD uses the 508x204 safe area and two green type sizes',async()=>{
  const ui=await launch(shared(),true)
  const {styles,children}=ui.glassesPage()
  const {left,right,top,bottom}=styles.padding
  assert.deepEqual([left,right,top,bottom],[16,16,8,8])
  const rows=children.filter(row=>row.styles)
  assert.deepEqual(Array.from(rows,row=>row.styles.fontSize),[22,26,22,22])
  assert.ok(rows.every(row=>row.styles.textColor===0x44ff66))
  const height=children.reduce((sum,row)=>sum+(row.styles?.height??row.props),0)
  assert.ok(height<=220-top-bottom)
  assert.ok(rows.at(-1).styles.width<=540-left-right)
})

test('phrase editor starts at the top, discards drafts on cancel/back and requires explicit save',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  for (const cancel of [()=>ui.click('取消'),()=>ui.back()]) {
    await ui.click('语音口令')
    const rows=ui.phonePage().children[0].children
    assert.equal(rows[0].props.str,'语音口令')
    assert.equal(rows[2].props.placeholder,'例如 芝麻开门')
    assert.equal(ui.read('例如'),'开锁')
    ui.input('例如','未保存')
    await cancel()
    assert.ok(ui.screen().includes('星河开门'))
  }
  expectNoSideEffects(e)
  await ui.click('语音口令')
  ui.input('例如','芝麻开门')
  await ui.click('保存并使用语音口令')
  assert.ok(ui.screen().includes('星河开门'))
  assert.match(ui.screen().join(' '),/说「芝麻开门」/)
  assert.deepEqual(e.writes,['door.preferences.v2'])
  assert.deepEqual(e.calls,[])
  const again=await launch(e,true)
  await again.click('语音口令')
  assert.equal(again.read('例如'),'芝麻开门')
})

test('validation and storage errors stay next to the phrase field and preserve the draft for retry',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  await ui.click('语音口令')
  ui.input('例如','123')
  await ui.click('保存并使用语音口令')
  assert.match(ui.screen().join(' '),/口令格式不合适/)
  assert.equal(ui.read('例如'),'123')
  e.failWrite='door.preferences.v2'
  ui.input('例如','芝麻开门')
  await ui.click('保存并使用语音口令')
  assert.match(ui.screen().join(' '),/设置未保存/)
  assert.equal(ui.read('例如'),'芝麻开门')
  expectNoSideEffects(e)
  delete e.failWrite
  await ui.click('保存并使用语音口令')
  assert.equal(ui.session.phrase,'芝麻开门')
  assert.ok(ui.screen().includes('星河开门'))
})

for (const [route,submit,code] of [
  ['登录通通锁并选锁','查找电子钥匙 · 不开锁',10007],
  [network,'只读检测 · 不开锁',10001],
]) {
  async function openLogin(e) {
    const ui=await launch(e,true)
    if (route!==network) await ui.click('蓝牙   ·   星河助手')
    await ui.click(route)
    return ui
  }

  test(route+' keeps local mistakes editable and allows a one-field correction',async()=>{
    const e=shared()
    const ui=await openLogin(e)
    assert.equal(ui.masked('手机号'),false)
    for (const field of ['登录密码','clientId','clientSecret']) assert.equal(ui.masked(field),true)
    const short={...form,'手机号':'130'+'0'.repeat(7)}
    fill(ui,short)
    await ui.click(submit)
    expectForm(ui,short)
    assert.match(ui.screen().join(' '),/当前 10 位/)
    expectNoSideEffects(e)
    ui.input('手机号',short['手机号']+'0')
    assert.doesNotMatch(ui.screen().join(' '),/当前 10 位/)
    await ui.click(submit)
    expectForm(ui)
    assert.ok(ui.session.canSave || ui.session.bleTarget)
    ui.input('锁别名','另一把合成测试锁')
    assert.ok(!ui.session.canSave && !ui.session.bleTarget)
    assert.deepEqual(e.writes,[])
  })

  test(route+' restores only rejected sign-ins, with a fixed two-minute retry window',async()=>{
    const e=shared()
    e.login=()=>Response.json({errcode:code,errmsg:'PRIVATE_server_detail'})
    const ui=await openLogin(e)
    fill(ui)
    await ui.click(submit)
    expectForm(ui,form)
    assert.ok(ui.screen().join(' ').includes(String(code)))
    assert.doesNotMatch(ui.screen().join(' '),/PRIVATE|dummy@example/)
    await ui.tick(119999)
    expectForm(ui,form)
    ui.input('手机号','123')
    await ui.click(submit)
    expectForm(ui,{...form,'手机号':'123'})
    await ui.tick(1)
    expectForm(ui)
    assert.deepEqual(e.calls,['/oauth2/token'])
    fill(ui)
    await ui.click(submit)
    ui.input('登录密码','PRIVATE_corrected')
    delete e.login
    await ui.click(submit)
    expectForm(ui)
    assert.ok(ui.session.canSave || ui.session.bleTarget)
    await ui.click('清空输入')
    assert.ok(!ui.session.canSave && !ui.session.bleTarget)
    if (route===network) e.gateway={errcode:-2012}
    else e.key={lockAlias:'另一把合成测试锁'}
    fill(ui)
    await ui.click(submit)
    expectForm(ui)
    assert.ok(!ui.session.canSave && !ui.session.bleTarget)
    assert.deepEqual(e.writes,[])
  })

  test(route+' drops rejected entries on hide, clear, back and late responses',async()=>{
    const e=shared()
    e.login=()=>new Response(null,{status:401})
    const ui=await openLogin(e)
    for (const reason of ['hide','clear','back','suspended']) {
      fill(ui)
      await ui.click(submit)
      expectForm(ui,form)
      ui.input('clientSecret','PRIVATE_edit')
      if (reason==='hide') { ui.phoneVisible(false); ui.phoneVisible(true) }
      if (reason==='clear') await ui.click('清空输入')
      if (reason==='back') { ui.back(); await ui.click(route) }
      if (reason==='suspended') { ui.suspend(120001); await ui.click(submit) }
      expectForm(ui)
    }
    assert.equal(e.calls.length,4)
    fill(ui)
    const pending=ui.click(submit)
    ui.back()
    await ui.click(route)
    await pending
    expectForm(ui)
    assert.deepEqual(e.writes,[])
  })
}

test('returning from another app resumes editing with an independent two-minute window on every trip',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  await ui.click(network)
  const partial={clientId:form.clientId}
  fill(ui,partial)
  ui.phoneVisible(false)
  await ui.tick(119999)
  ui.phoneVisible(true)
  expectForm(ui,partial)
  // A field editor can stay on screen longer than the background deadline.
  await ui.tick(120001)
  expectForm(ui,partial)
  fill(ui)
  ui.phoneVisible(false)
  await ui.tick(119999)
  ui.phoneVisible(true)
  expectForm(ui,form)
  ui.input('登录密码','PRIVATE_edited')
  ui.phoneVisible(false)
  await ui.tick(119999)
  ui.phoneVisible(true)
  expectForm(ui,{...form,'登录密码':'PRIVATE_edited'})
  expectNoSideEffects(e)
})

test('draft expires at 120 seconds, even with duplicate hide events or suspended timers',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  await ui.click(network)
  fill(ui)
  ui.phoneVisible(false)
  await ui.tick(119999)
  ui.phoneVisible(false)
  await ui.tick(1)
  expectForm(ui)
  ui.phoneVisible(true)
  expectForm(ui)
  for(const elapsed of [119999,120000,180000,-1]) {
    fill(ui)
    ui.phoneVisible(false)
    ui.suspend(elapsed)
    ui.phoneVisible(true)
    expectForm(ui,elapsed===119999 ? form : {})
    ui.input('clientId','PRIVATE_new')
    await ui.tick(120001)
    assert.equal(ui.read('clientId'),'PRIVATE_new')
  }
  expectNoSideEffects(e)
})

test('manual clear, leaving network settings and hiding a pairing code all discard their fields',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  await ui.click(network)
  fill(ui)
  await ui.click('清空输入')
  expectForm(ui)
  fill(ui)
  await ui.click('返回设置')
  await ui.click(network)
  expectForm(ui)
  await ui.click('返回设置')
  await ui.click('蓝牙   ·   星河助手')
  ui.input('配对码','012345678901')
  ui.phoneVisible(false)
  assert.equal(ui.read('配对码'),'')
  ui.phoneVisible(true)
  assert.equal(ui.read('配对码'),'')
  expectNoSideEffects(e)
})

test('submitting clears fields synchronously; hiding the phone aborts the probe or discards its preview',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  await ui.click(network)
  fill(ui)
  const checking=ui.click('只读检测 · 不开锁')
  expectForm(ui)
  assert.equal(ui.session.phase,'probe')
  ui.phoneVisible(false)
  await checking
  assert.equal(ui.session.canSave,false)
  assert.deepEqual(e.calls,['/oauth2/token'])
  ui.phoneVisible(true)
  expectForm(ui)
  fill(ui)
  await ui.click('只读检测 · 不开锁')
  expectForm(ui)
  assert.equal(ui.session.canSave,true)
  ui.phoneVisible(false)
  ui.phoneVisible(true)
  expectForm(ui)
  assert.equal(ui.session.canSave,false)
  assert.deepEqual(e.calls,['/oauth2/token','/oauth2/token','/v3/key/list','/v3/lock/queryElectricQuantity'])
  assert.deepEqual(e.writes,[])
})

test('setup explains the Android assistant, gateway and rehearsal limits before login',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  assert.match(ui.screen().join(' '),/首次使用请先选锁，再配对助手/)
  assert.match(ui.screen().join(' '),/在线网关.*未完成全流程实测/)
  await ui.click('蓝牙   ·   星河助手')
  assert.match(ui.screen().join(' '),/Android.*星河助手.*eternityTian\/xinghe-door.*Releases/)
  await ui.click('登录通通锁并选锁')
  assert.match(ui.screen().join(' '),/限期授权管理员.*通通锁开放平台中国站/)
  await ui.click('返回蓝牙设置')
  await ui.click('返回设置')
  await ui.click(network)
  assert.match(ui.screen().join(' '),/在线网关.*远程权限.*演练或停止待命都无法阻止远程开锁/)
  expectNoSideEffects(e)
})

test('existing Bluetooth pairing shows the network setup path and keeps the voice prompt off the phone',async()=>{
  const e=shared()
  e.db.set('door.paired.v1','a'.repeat(64))
  const ui=await launch(e,true)
  assert.ok(ui.screen().some(text=>text.includes('联网检测')))
  assert.doesNotMatch(ui.screen().join(' '),/按旋钮开始收音|请先隐藏手机/)
  await ui.click(network)
  const screen=ui.screen()
  assert.ok(screen.indexOf('只读检测 · 不开锁')>0)
  assert.ok(screen.indexOf('只读检测 · 不开锁')<screen.indexOf('管理网络开锁'))
  assert.doesNotMatch(screen.join(' '),/按旋钮开始收音|请先隐藏手机/)
  assert.equal(e.calls.length,0)
})

test('phone workflow probes, opts in, then a fresh glasses launch submits via cloud exactly once with no APK', async()=>{
  const e=shared()
  const setup=await launch(e,true)
  await setup.click(network)
  fill(setup)
  await setup.click('只读检测 · 不开锁')
  assert.equal(setup.session.canSave,true,setup.session.detail)
  assert.equal(e.disk.size,0)
  await setup.click('加密保存并切换到网络语音')
  assert.equal(setup.session.route,'network')
  assert.equal(setup.session.automatic,false)
  await setup.click('返回设置')
  await setup.click('设置网络打开即开锁')
  assert.equal(setup.session.automatic,false)
  await setup.click('确认启用网络打开即开锁')
  assert.equal(setup.session.automatic,true)
  await setup.tick(15000)
  assert.deepEqual(e.calls,['/oauth2/token','/v3/key/list','/v3/lock/queryElectricQuantity'])
  assert.doesNotMatch(JSON.stringify([...e.db]),/PRIVATE|dummy|合成测试锁/)
  const app=await launch(e,false)
  await app.tick(1000)
  assert.equal(app.session.title,'开锁指令成功',app.session.detail)
  assert.equal(e.db.get("door.remoteSuccess.v1"), e.now)
  assert.equal(e.post.lockId,'222')
  assert.equal(e.post.accessToken,'PRIVATE_fake_token')
  const quick=await launch(e,false)
  await quick.tick(3000)
  assert.equal(quick.session.spent,true)
  assert.deepEqual(e.calls.slice(3),['/v3/key/list','/v3/lock/unlock'])
  const manage=await launch(e,true)
  await manage.click(network)
  await manage.click('清除本地网络授权')
  await manage.click('确认清除授权')
  assert.equal(e.disk.size,0)
  await manage.tick(60000)
  const cleared=await launch(e,false)
  await cleared.tick(1000)
  assert.equal(cleared.session.usable,false)
  assert.equal(e.calls.length,5)
})

test('Bluetooth settings save an explicitly selected key without a gateway and keep pairing on clear',async()=>{
  const e=shared()
  e.key={remoteEnable:0}
  e.db.set('door.paired.v1','a'.repeat(64))
  const ui=await launch(e,true)
  assert.equal(ui.session.usable,false)
  await ui.click('蓝牙   ·   星河助手')
  await ui.click('登录通通锁并选锁')
  fill(ui)
  ui.phoneVisible(false)
  ui.suspend(51000)
  ui.phoneVisible(true)
  expectForm(ui,form)
  await ui.click('查找电子钥匙 · 不开锁')
  expectForm(ui)
  assert.equal(ui.session.bleTarget,form['锁别名'],ui.session.detail)
  assert.equal(e.disk.size,0)
  await ui.click('保存「合成测试锁」并使用蓝牙')
  assert.equal(ui.session.usable,true,ui.session.detail)
  assert.equal(ui.session.automatic,false)
  assert.equal(e.disk.size,1)
  assert.doesNotMatch(JSON.stringify([...e.db]),/PRIVATE|dummy|合成测试锁|01:23/)
  await ui.click('返回蓝牙设置')
  await ui.click('立即同步蓝牙钥匙')
  assert.deepEqual(e.calls,['/oauth2/token','/v3/key/list','/v3/key/list'])
  await ui.click('返回设置')
  await ui.click('设置蓝牙打开即开锁')
  await ui.click('确认启用蓝牙打开即开锁')
  assert.equal(ui.session.automatic,true)
  const reboot=await launch(e,true)
  assert.equal(reboot.session.automatic,true)
  await reboot.click('语音口令')
  assert.match(reboot.screen().join(' '),/保存后将关闭「打开即开锁」/)
  reboot.input('例如','芝麻开门')
  await reboot.click('取消')
  assert.equal(reboot.session.automatic,true)
  await reboot.click('语音口令')
  reboot.input('例如','芝麻开门')
  await reboot.click('保存并使用语音口令')
  assert.equal(reboot.session.automatic,false)
  assert.equal(reboot.session.phrase,'芝麻开门')
  assert.equal(reboot.session.usable,true)
  assert.equal(reboot.session.route,'bluetooth')
  await reboot.click('设置蓝牙打开即开锁')
  await reboot.click('确认启用蓝牙打开即开锁')
  await reboot.click('蓝牙   ·   星河助手')
  await reboot.click('清除本机蓝牙钥匙')
  await reboot.click('确认清除蓝牙钥匙')
  assert.equal(reboot.session.paired,true)
  assert.equal(reboot.session.automatic,false)
  assert.equal(reboot.session.usable,false)
  assert.equal(e.disk.size,0)
  assert.equal(e.calls.length,3)
})

test('BLE preview is never carried across app changes and never used for remote unlocking',async()=>{
  const e=shared()
  const ui=await launch(e,true)
  await ui.click('蓝牙   ·   星河助手')
  await ui.click('登录通通锁并选锁')
  for (const reason of ['hide','expire','navigate']) {
    fill(ui)
    await ui.click('查找电子钥匙 · 不开锁')
    assert.equal(ui.session.canSave,false)
    assert.ok(ui.session.bleTarget)
    if (reason==='hide') { ui.phoneVisible(false);ui.phoneVisible(true) }
    if (reason==='expire') await ui.tick(90000)
    if (reason==='navigate') await ui.click('返回蓝牙设置')
    assert.equal(ui.session.bleTarget,'')
    await ui.session.useBluetooth(true)
    assert.equal(ui.session.usable,false)
    assert.equal(e.disk.size,0)
  }
  assert.ok(e.calls.every(x => x==='/oauth2/token' || x==='/v3/key/list'))
})
