import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { setImmediate } from 'node:timers/promises'
import ts from 'typescript'

// Resolve only the SDK import. No test opens a real socket or uses a live timer.
const source = readFileSync(new URL('../src/transport.ts', import.meta.url), 'utf8')
const code = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText
const suffix = '123456789abc4def812'

async function start({ source = 'g', connect, send } = {}) {
  let now = 10000
  const events = new Map()
  const results = [], writes = [], connects = [], timers = new Map()
  let closes = 0
  function on(event, callback) {
    events.set(event, callback)
    return () => events.delete(event)
  }
  class TcpSocket {
    onData(fn) { return on('data', fn) }
    onError(fn) { return on('error', fn) }
    onClose(fn) { return on('close', fn) }
    async connect(options) { connects.push({...options}); await connect?.() }
    async send(bytes) { writes.push(new TextDecoder().decode(bytes)); await send?.() }
    async close() { closes++ }
  }
  const sdk = {TcpSocket, TextEncoder, crypto:{randomUUID: () => '12345678-9ABC-4DEF-8123-000000000000'}}
  const api = {}
  runInNewContext(code, {
    exports: api,
    require(name) { assert.equal(name, 'rapp'); return sdk },
    Date: { now: () => now },
    setTimeout(fn, ms) { timers.set(fn, ms); return fn },
    clearTimeout(fn) { timers.delete(fn) },
  })
  const cancel = api.ping(source, result => results.push({...result}))
  await setImmediate()
  return {
    results, writes, connects, cancel, events,
    advance(ms) { now += ms },
    data(text) { events.get('data')(new TextEncoder().encode(text)) },
    timeout() {
      const [[fn,ms]] = timers
      assert.equal(ms, 5000)
      now += ms
      fn()
    },
    cleaned() {
      assert.equal(events.size, 0)
      assert.equal(timers.size, 0)
      assert.equal(closes, 1)
    },
  }
}

test('a fragmented exact reply completes the local round trip once for all sources', async () => {
  for (const source of ['g', 'v', 'p']) {
    const mock = await start({source})
    const id = source + suffix
    assert.deepEqual(mock.connects, [{host:'127.0.0.1', port:38761, tls:false, connectTimeoutMs:5000}])
    assert.deepEqual(mock.writes, ['PING ' + id + '\n'])
    const late = mock.events.get('error')
    for (const char of 'PONG ' + id) mock.data(char)
    assert.equal(mock.results.length, 0)
    mock.advance(32)
    mock.data('\n')
    late({code:'NETWORK_ERROR'})
    mock.cancel()
    assert.equal(mock.results.length, 1)
    const [result] = mock.results
    assert.equal(result.id, id)
    assert.equal(result.ok, true)
    assert.equal(result.ms, 32)
    mock.cleaned()
  }
})

test('wrong source, stale ID, CRLF, non-ASCII and excess bytes all fail closed', async () => {
  const exact = 'PONG g' + suffix
  for (const reply of ['PONG v' + suffix + '\n', exact.slice(0,-1) + 'a\n', exact + '\r\n',
    'PONG 中\n', exact + '\nextra', exact + '\n' + exact + '\n']) {
    const mock = await start()
    mock.data(reply)
    assert.equal(mock.results[0].ok, false)
    mock.cleaned()
  }
})

test('a truncated reply followed by close is a failure', async () => {
  const mock = await start()
  mock.data('PONG g' + suffix)
  mock.events.get('close')({reason:'remote'})
  assert.equal(mock.results[0].ok, false)
  mock.cleaned()
})

test('denied permission and send failure are reported without leaking host details', async () => {
  const denied = async () => { throw Object.assign(Error('private host data'), {code:'PERMISSION_DENIED'}) }
  for (const place of ['connect', 'send']) {
    const mock = await start({[place]:denied})
    assert.equal(mock.results[0].ok, false)
    assert.match(mock.results[0].message, /拒绝/)
    assert.doesNotMatch(mock.results[0].message, /private/)
    mock.cleaned()
  }
})

test('timeout invalidates callbacks even if a valid response is queued', async () => {
  const mock = await start()
  const late = mock.events.get('data')
  mock.timeout()
  late(new TextEncoder().encode('PONG g' + suffix + '\n'))
  assert.equal(mock.results.length, 1)
  assert.equal(mock.results[0].ok, false)
  assert.equal(mock.results[0].ms, 5000)
  mock.cleaned()
})

test('late response loses even when the host delays the timeout callback', async () => {
  for (const delta of [5000, 6500, -5]) {
    const mock = await start()
    mock.advance(delta)
    mock.data('PONG g' + suffix + '\n')
    assert.equal(mock.results[0].ok, false)
    assert.match(mock.results[0].message, /超时/)
    mock.cleaned()
  }
})

test('cancel while connecting is silent and prevents a later write', async () => {
  const pending = Promise.withResolvers()
  const mock = await start({connect: () => pending.promise})
  mock.cancel()
  mock.cancel()
  pending.resolve()
  await setImmediate()
  assert.deepEqual(mock.results, [])
  assert.deepEqual(mock.writes, [])
  mock.cleaned()
})

test('timeout before connection or data before request never sends a ping', async () => {
  for (const early of [false, true]) {
    const pending = Promise.withResolvers()
    const mock = await start({connect: () => pending.promise})
    if (early) mock.data('PONG g' + suffix + '\n')
    else mock.advance(5200)
    pending.resolve()
    await setImmediate()
    assert.equal(mock.results[0].ok, false)
    assert.deepEqual(mock.writes, [])
    mock.cleaned()
  }
})
