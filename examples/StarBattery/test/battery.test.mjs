import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import { createHmac } from 'node:crypto'
import ts from 'typescript'

// Deterministic, synthetic interoperability vector. No device, network or real credentials.
const pin = '012345678901'
const key = '2f03d5fbd2a5bb7e64fdb9bd7ee3a7d9f937a5d1e54f811a3c3c392d9cc65173'
const c = '22'.repeat(16)
const s = '33'.repeat(16)
const prove = 'c59d617dd38fd67eb14795b2159ce80fc855806d37b6f83e8214bd9863f99ac5'
const paired = 'PAIRED fb0fcaad59ab5ff6aec26102b3842570acd4fccb513787c7eccbe35e5505a4d5\n'
const readTag = 'bcf88d9f6989586d95f24ccb0f1c8704fd8911ca82a87125d32529b73cce111b'
const broadcast = 'RESULT 1074 3795a86e17af9f8999bd47ed8c031155be3535a723946c973b173c04cb374588\n'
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
      async remove() { saved = null },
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
      createHmac,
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
    get saved() { return saved },
    get client() { return clients.at(-1) },
    async run(kind = 'query', digits = pin) {
      const done = (...args) => results.push(args)
      const cancel = kind === 'pair' ? api.pair(digits,done) : api.query(done)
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
      assert.ok(!/([a-f0-9]{32}|synthetic private detail|012345678901|PROVE |PAIR |RESULT |HELLO |READ )/.test(JSON.stringify(results)))
    },
  }
}

test('missing approval, broken storage and non-digit codes cannot connect', async () => {
  for (const config of [{saved:null},{saved:'invalid'},{storageFailure:'get'}]) {
    const app = host(config)
    await app.run()
    assert.equal(app.results[0][0],null)
    for (const digits of ['', '12345678901', '1234567890123', '012345 78901', '12345678901A'])
      await app.run('pair',digits)
    assert.ok(app.results.slice(1).every(([ok])=>!ok))
    assert.equal(app.clients.length,0)
    app.clean()
  }
})

test('fixed interoperability vector with leading zero, fragmented proof and readback', async () => {
  const app = host({saved:null})
  assert.equal(await app.api.isPaired(),false)
  await app.run('pair')
  const pair = app.client
  assert.equal(pair.options.host,'127.0.0.1')
  assert.equal(pair.options.port,38771)
  pair.fragmented(challenge)
  assert.deepEqual(pair.writes,['PAIR '+c+'\n','PROVE '+prove+'\n'])
  assert.equal(app.saved,null)
  const close = pair.events.get('close')
  pair.fragmented(paired)
  close()
  await setImmediate()
  assert.equal(app.results.length,1)
  assert.equal(app.results[0][0],true)
  assert.equal(app.saved,key)
  assert.equal(await app.api.isPaired(),true)
  await app.run()
  const read = app.client
  assert.equal(read.options.host,'127.0.0.1')
  assert.equal(read.options.port,38772)
  const previous = app.timer(5000)
  read.fragmented(challenge)
  previous()
  app.timer(30000)
  assert.deepEqual(read.writes,['HELLO '+c+'\n','READ '+readTag+'\n'])
  read.fragmented(broadcast)
  assert.equal(app.results[1][0].percent,74)
  assert.equal(app.results[1][0].broadcast,true)
  assert.deepEqual(app.sizes,[16,16])
  await app.api.forget()
  assert.equal(await app.api.isPaired(),false)
  app.clean()
})

test('failed confirmation, replay and wrong code never persist or disclose a key', async () => {
  const old = 'a'.repeat(64)
  for (const [digits,reply] of [[pin,'DENIED\n'], [pin,'PAIRED '+prove+'\n'],
    [pin,paired+paired], ['012345678902',paired], [pin,result(74)]]) {
    const app = host({saved:old})
    await app.run('pair',digits)
    app.client.data(challenge)
    app.client.data(reply)
    await setImmediate()
    assert.equal(app.results[0][0],false)
    assert.equal(app.saved,old)
    assert.ok(app.client.writes.every(line => !line.includes(old) && !line.includes(digits) && !line.includes(key)))
    app.clean()
  }
  const app = host({saved:null,storageFailure:'set'})
  await app.run('pair')
  app.client.data(challenge)
  app.client.data(paired)
  await setImmediate()
  assert.equal(app.results[0][0],false)
  assert.equal(await app.api.isPaired(),false)
  app.clean()
})

test('signed codes distinguish measured, advertised and all eight failure cases', async () => {
  const app = host()
  const messages = new Set()
  for (const code of [0,1,9,10,99,100,1001,1009,1010,1099,1100,-1,-2,-3,-4,-5,-6,-7,-8]) {
    await app.run()
    app.client.data(challenge)
    app.client.data(result(code))
    const [value,message] = app.results.at(-1)
    if (code < 0) {
      assert.equal(value,null)
      messages.add(message)
    } else {
      assert.equal(value.percent,code % 1000)
      assert.equal(value.broadcast,code > 1000)
    }
    app.clean()
  }
  assert.equal(messages.size,8)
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
  assert.deepEqual(app.results.map(([value]) => value?.percent ?? null),[74,null])
  app.clean()
})

test('reject invalid ranges, ambiguous codes, bad signatures and mismatched handshake values', async () => {
  for (const response of [
    result('01'), result('101'), result('-9'), result(1000), result(1101), result('0999'), result('-0'), result('+3'), result('3.5'),
    result(74,c,c), result(74,s,s), result(74).replace('74 ', '75 '),
    'RESULT -5 ' + '0'.repeat(64) + '\n', 'RESULT 74 ' + readTag.toUpperCase() + '\n',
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
    result(50), '非法回复\n', 'a'.repeat(78), 'DENIED\n', 'BUSY\n',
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
      const line = stage === 'pair' ? paired : stage === 'result' ? result(74) : challenge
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
  const cancel = await app.run()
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
  data(new TextEncoder().encode(readTag + '\n'))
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
    assert.match(app.results[0][1],/连接|待命/)
    app.clean()
  }
})
