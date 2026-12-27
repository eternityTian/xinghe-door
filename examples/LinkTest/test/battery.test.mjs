import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import { createHash, createHmac } from 'node:crypto'
import ts from 'typescript'

// Deterministic, synthetic interoperability vector. No device, network or real credentials.
const key = '11'.repeat(32)
const c = '22'.repeat(16)
const s = '33'.repeat(16)
const tag = '3138BB9B'
const readTag = '7272a1e3fc42be44a60e050b005d672791c8f9d86a5b9600ee28d2df8b63ce83'
const result74 = 'f53aec15666ebb5a5debbaa3eb6018855baf2276a14a958d2ab39e871497f41a'
const resultMinus5 = '3782b8a35538ba17c3a01b54ef01b434210b12dc5e3cf501fdce13cb50feaad7'
const src = readFileSync(new URL('../src/battery.ts', import.meta.url), 'utf8')
const code = ts.transpileModule(src, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText
const challenge = 'CHALLENGE ' + s + '\n'
function result(value, client = c, server = s) {
  const hmac = createHmac('sha256', key).update(['RESULT', client, server, value].join(' ')).digest('hex')
  return 'RESULT ' + value + ' ' + hmac + '\n'
}

function host({saved = key, connect, write, storageFailure, random} = {}) {
  let now = 10000
  const clients = [], timers = new Map(), sizes = [], logs = [], results = []
  const api = {}
  class TcpSocket {
    events = new Map()
    writes = []
    closed = false
    constructor() { clients.push(this) }
    listen(name, fn) { this.events.set(name,fn); return () => this.events.delete(name) }
    onData(fn) { return this.listen('data',fn) }
    onError(fn) { return this.listen('error',fn) }
    onClose(fn) { return this.listen('close',fn) }
    async connect(opts) { this.options = {...opts}; await connect?.() }
    async send(bytes) { this.writes.push(new TextDecoder().decode(bytes)); await write?.() }
    async close() { this.closed = true }
    data(text) { this.events.get('data')(new TextEncoder().encode(text)) }
    fragmented(text) { for (const ch of text) this.data(ch) }
  }
  function log(...args) { logs.push(args) }
  const sdk = {
    TcpSocket, TextEncoder,
    storage: {
      async get() {
        if (storageFailure === 'get') throw Error('synthetic private detail')
        return saved
      },
      async set(_name, value) {
        if (storageFailure === 'set') throw Error('synthetic private detail')
        saved = value
      },
    },
    crypto: {
      createHash, createHmac,
      randomBytes(size) {
        sizes.push(size)
        return random?.(size) ?? Buffer.alloc(size, size === 32 ? 0x11 : 0x22)
      },
    },
  }
  runInNewContext(code, {
    require(name) { assert.equal(name,'rapp'); return sdk },
    exports: api, Date: {now: () => now},
    console: {log, info:log, warn:log, error:log, debug:log},
    setTimeout(fn, ms) { timers.set(fn,ms); return fn },
    clearTimeout(fn) { timers.delete(fn) },
  })
  return {
    api, clients, results, sizes,
    get client() { return clients.at(-1) },
    async run(kind = 'query') {
      const cancel = api[kind]((...args) => results.push(args))
      await setImmediate()
      return cancel
    },
    advance(ms) { now += ms },
    timer(ms) {
      assert.equal(timers.size,1)
      const [[fn,delay]] = timers
      assert.equal(delay,ms)
      return fn
    },
    clean() {
      assert.equal(timers.size,0)
      for (const client of clients) {
        assert.equal(client.events.size,0)
        assert.ok(client.closed)
      }
      assert.equal(logs.length,0)
      assert.ok(!/([a-f0-9]{32}|synthetic private detail|PAIR |RESULT |HELLO |READ )/.test(JSON.stringify(results)))
    },
  }
}

test('query and fingerprint alone cannot create a key or open a socket before pairing', async () => {
  const app = host({saved:null})
  assert.equal(await app.api.fingerprint(),'')
  await app.run()
  assert.equal(app.clients.length,0)
  assert.equal(app.results[0][0],null)
  assert.equal(app.sizes.length,0)
  app.clean()
})

test('pairing uses one persisted random value, verifies the fingerprint and distinguishes pending approval', async () => {
  const app = host({saved:null})
  for (const [state, expected] of [['PENDING',false],['PAIRED',true]]) {
    await app.run('pair')
    assert.equal(await app.api.fingerprint(),tag)
    const {client} = app
    assert.equal(client.options.host,'127.0.0.1')
    assert.equal(client.options.port,38761)
    assert.equal(client.writes.length,1)
    assert.ok(client.writes[0] === 'PAIR ' + key + '\n')
    client.fragmented(state + ' ' + tag + '\n')
    assert.equal(app.results.at(-1)[0],expected)
    app.clean()
  }
  assert.deepEqual(app.sizes,[32])
})

test('concurrent pairing retries share one write and both reject a wrong fingerprint', async () => {
  const app = host({saved:null})
  await Promise.all([app.run('pair'), app.run('pair')])
  assert.deepEqual(app.sizes,[32])
  assert.equal(app.clients.length,2)
  for (const client of app.clients) client.data('PAIRED 00000000\n')
  assert.deepEqual(app.results.map(([ok])=>ok),[false,false])
  app.clean()
})

test('storage failure or corruption cannot yield a transient or overwritten pairing', async () => {
  for (const config of [{saved:'bad'}, {storageFailure:'get'}, {storageFailure:'set', saved:null}]) {
    const app = host(config)
    await app.run('pair')
    assert.equal(app.results[0][0],false)
    assert.equal(app.clients.length,0)
    assert.equal(await app.api.fingerprint(),'')
    app.clean()
  }
})

test('fixed Android interoperability vector, fragmented challenge and signed battery response', async () => {
  const app = host()
  await app.run()
  const {client} = app
  assert.equal(client.options.host,'127.0.0.1')
  assert.equal(client.options.port,38762)
  assert.ok(client.writes[0] === 'HELLO ' + c + '\n')
  const oldTimer = app.timer(5000)
  client.fragmented(challenge)
  assert.ok(client.writes[1] === 'READ ' + readTag + '\n')
  assert.ok(client.writes.every(line => !line.includes(key)))
  oldTimer()
  assert.equal(app.results.length,0)
  app.timer(30000)
  const late = client.events.get('error')
  client.fragmented('RESULT 74 ' + result74 + '\n')
  late(Error('synthetic private detail'))
  assert.equal(app.results.length,1)
  assert.equal(app.results[0][0],74)
  app.clean()
})

test('each query uses fresh randomness and rejects a replay from an older query', async () => {
  let ix = 0
  const app = host({random: size => Buffer.alloc(size,0x22 + ix++)})
  for (let i=0;i<2;i++) {
    await app.run()
    app.client.data(challenge)
    app.client.data(result(74))
  }
  assert.deepEqual(app.sizes,[16,16])
  assert.ok(app.clients[0].writes[0] !== app.clients[1].writes[0])
  assert.deepEqual(app.results.map(([value]) => value),[74,null])
  app.clean()
})

test('signed codes include zero battery, full battery and all five distinct failures', async () => {
  const app = host()
  const messages = new Set()
  for (const code of [0,1,99,100,-1,-2,-3,-4,-5]) {
    await app.run()
    app.client.data(challenge)
    app.client.data(code === -5 ? 'RESULT -5 ' + resultMinus5 + '\n' : result(code))
    const [value,message] = app.results.at(-1)
    assert.equal(value,code < 0 ? null : code)
    if (code < 0) messages.add(message)
    app.clean()
  }
  assert.equal(messages.size,5)
})

test('reject invalid ranges, ambiguous codes, bad signatures and mismatched handshake values', async () => {
  for (const response of [
    result('01'), result('101'), result('-6'), result('-0'), result('+3'), result('3.5'),
    result(74,c,c), result(74,s,s), result(74).replace('74 ', '75 '),
    'RESULT -5 ' + '0'.repeat(64) + '\n', 'RESULT 74 ' + result74.toUpperCase() + '\n',
    result(74) + 'x', result(74).replace('\n','\r\n'),
  ]) {
    const app = host()
    await app.run()
    app.client.data(challenge)
    app.client.data(response)
    assert.equal(app.results[0][0],null)
    assert.match(app.results[0][1],/验证/)
    app.clean()
  }
})

test('invalid challenges and unexpected payloads never trigger READ', async () => {
  for (const frame of [
    'CHALLENGE ' + 'F'.repeat(32) + '\n', 'CHALLENGE x\n', challenge + challenge,
    result(50), '非法回复\n', 'a'.repeat(77), 'DENIED\n', 'BUSY\n',
  ]) {
    const app = host()
    await app.run()
    app.client.data(frame)
    assert.equal(app.client.writes.length,1)
    assert.equal(app.results[0][0],null)
    app.clean()
  }
})

test('pairing and challenge time out after 5s, results after 30s, even with delayed timers', async () => {
  for (const stage of ['pair','challenge','result']) {
    for (const fire of [true,false]) {
      const app = host()
      await app.run(stage === 'pair' ? 'pair' : 'query')
      if (stage === 'result') app.client.data(challenge)
      const ms = stage === 'result' ? 30000 : 5000
      const fn = app.timer(ms)
      const data = app.client.events.get('data')
      app.advance(ms)
      if (fire) fn()
      const line = stage === 'pair' ? 'PAIRED ' + tag + '\n' : stage === 'result' ? result(74) : challenge
      data(new TextEncoder().encode(line))
      assert.equal(app.results.length,1)
      assert.match(app.results[0][1],/超时/)
      assert.equal(app.client.writes.length,stage === 'result' ? 2 : 1)
      app.clean()
    }
  }
})

test('cancel is silent while connecting and during a partially received reply', async () => {
  const wait = Promise.withResolvers()
  const app = host({connect: () => wait.promise})
  const cancel = await app.run('pair')
  cancel()
  cancel()
  wait.resolve()
  await setImmediate()
  assert.equal(app.client.writes.length,0)
  const stop = await app.run()
  app.client.data(challenge)
  app.client.data('RESULT 74 ')
  const data = app.client.events.get('data')
  stop()
  data(new TextEncoder().encode(result74 + '\n'))
  assert.equal(app.results.length,0)
  app.clean()
})

test('transport errors and close do not disclose raw data', async () => {
  const fail = async () => { throw Error('synthetic private detail') }
  for (const config of [{connect:fail},{write:fail},{}]) {
    const app = host(config)
    await app.run()
    if (!config.connect && !config.write) app.client.events.get('close')({reason:'remote'})
    assert.equal(app.results.length,1)
    assert.equal(app.results[0][0],null)
    assert.equal(app.results[0][1],'手机请先点等待眼镜查询')
    app.clean()
  }
})
