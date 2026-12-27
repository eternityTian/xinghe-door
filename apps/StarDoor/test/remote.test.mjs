import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { setImmediate as flush } from 'node:timers/promises'
import { runInNewContext } from 'node:vm'
import ts from 'typescript'
import * as aes from '@noble/ciphers/aes.js'

const compile = name => ts.transpileModule(readFileSync(new URL('../src/' + name + '.ts', import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText
const cloudCode = compile('cloud'), doorCode = compile('door'), remoteCode = compile('remote')
const now = 1750000000000
const binding = 'aa'.repeat(24)
const grant = {
  clientId: 'mock-id', accessToken: 'PRIVATE+%&=', alias: '测试门', lockId: 49, keyId: 71,
  expiresAt: now + 600000,
}
const key = {
  lockId: grant.lockId, keyId: grant.keyId, lockAlias: grant.alias, keyStatus: 110401,
  keyRight: 1, userType: 110302, remoteEnable: 1, startDate: now - 3000, endDate: grant.expiresAt,
}
const list = (changes = {}) => Response.json({
  pageNo: 1, pageSize: 20, pages: 1, total: 1, list: [{ ...key, ...changes }],
})
const journal = 'door.remoteReceipt.v1', cooldown = 'door.lastCommit.v1'
const denied = () => { throw new Error('PRIVATE SDK diagnostic') }

// Real authorization parser and Bluetooth cooldown, fake vault, clock and transport.
// No global fetch, hardware or external credentials are exposed to the sandbox.
function host({ store = new Map(), time = now, keys = () => list(),
  unlock = () => Response.json({ errcode: 0 }), fault = '', afterSet } = {}) {
  const cloud = {}, door = {}, api = {}, logs = [], timers = new Set()
  const calls = [], posts = [], receipts = [], commits = []
  let visible = true, saved = { binding, grant: { ...grant } }
  const storage = {
    async get(k) { if (fault === 'get:' + k) denied(); return store.get(k) ?? null },
    async set(k, v) {
      if (fault === 'set:' + k) denied()
      store.set(k, v)
      await afterSet?.(k)
    },
    async remove(k) { if (fault === 'remove:' + k) denied(); store.delete(k) },
  }
  const sdk = {
    storage, AbortController, TextEncoder,
    async fetch(url, options) {
      const call = { url, options, fields: Object.fromEntries(new URLSearchParams(options.body)) }
      calls.push(call)
      if (url === 'https://cnapi.ttlock.com/v3/key/list') return keys(call)
      if (url !== 'https://cnapi.ttlock.com/v3/lock/unlock') denied()
      posts.push({ ...call, reserved: [store.get(cooldown), store.get(journal)], commits: commits.length })
      return unlock(call)
    },
  }
  const log = (...args) => logs.push(args)
  const context = {
    console: { log, error: log, info: log, debug: log, warn: log },
    Date: { now: () => time }, URLSearchParams, TextDecoder,
    setTimeout(fn, ms) { const task = { fn, at: time + ms }; timers.add(task); return task },
    clearTimeout(task) { timers.delete(task) },
    require(name) {
      if (name === '@noble/ciphers/aes.js') return aes
      if (name === 'rapp') return sdk
      if (name === './cloud') return cloud
      if (name === './door') return door
      if (name === './vault') return { async readGrant() { return structuredClone(saved) } }
      throw new Error('unexpected module')
    },
  }
  runInNewContext(cloudCode, { ...context, exports: cloud })
  runInNewContext(doorCode, { ...context, exports: door })
  runInNewContext(remoteCode, { ...context, exports: api })
  return {
    api, door, calls, posts, receipts, commits, store,
    get codes() { return receipts.map(([code]) => code) },
    hide() { visible = false },
    save(value) { saved = value },
    async start(tag = binding, issued = time) {
      const op = api.remoteRequest(tag, () => visible, () => commits.push(time),
        (...args) => receipts.push(args), issued)
      await flush()
      return op
    },
    async advance(ms, fire = true) {
      time += ms
      if (fire) for (const task of timers) {
        if (task.at > time) continue
        timers.delete(task)
        task.fn()
        await flush()
      }
    },
    clean() {
      assert.equal(timers.size, 0)
      assert.deepEqual(logs, [])
      assert.doesNotMatch(JSON.stringify(receipts), /PRIVATE|accessToken|测试门|https:/)
    },
  }
}

test('one authenticated form POST only after durable reservation, explicit numeric success clears pending', async () => {
  const h = host()
  await h.start()
  assert.deepEqual(h.codes, [1])
  assert.deepEqual(h.commits, [now])
  assert.equal(h.calls.length, 2)
  assert.equal(h.posts.length, 1)
  const [post] = h.posts
  assert.deepEqual(post.reserved, [now, now])
  assert.equal(post.commits, 1)
  assert.equal(post.options.method, 'POST')
  assert.equal(post.options.redirect, 'error')
  assert.equal(post.options.cache, 'no-store')
  assert.equal(post.options.credentials, 'omit')
  assert.equal(post.options.headers['Content-Type'], 'application/x-www-form-urlencoded')
  assert.deepEqual(post.fields, {
    clientId: grant.clientId, accessToken: grant.accessToken, lockId: String(grant.lockId), date: String(now),
  })
  assert.equal(await h.api.pendingReceipt(), false)
  assert.equal(await h.door.coolingDown(), true)
  await h.start()
  assert.equal(h.posts.length, 1)
  h.clean()
})

test('Bluetooth and network share a 30 second cooldown in both directions', async () => {
  const h = host()
  await h.door.markCommit()
  await h.advance(29999)
  await h.start()
  assert.deepEqual(h.codes, [null])
  assert.equal(h.posts.length, 0)
  await h.advance(1)
  await h.start()
  assert.deepEqual(h.codes, [null, 1])
  assert.equal(h.posts.length, 1)
  assert.equal(await h.door.coolingDown(), true)
  await h.advance(30000)
  assert.equal(await h.door.coolingDown(), false)
  h.clean()
})

test('missing, changed, expired or stale local authorization never reaches the network', async () => {
  for (const saved of [null, { binding: 'bb'.repeat(24), grant },
    { binding, grant: { ...grant, expiresAt: now } }, { binding, grant: { ...grant, lockId: 0 } }]) {
    const h = host()
    h.save(saved)
    await h.start()
    assert.deepEqual(h.codes, [null])
    assert.equal(h.calls.length, 0)
    h.clean()
  }
  for (const age of [-1, 10000]) {
    const h = host()
    await h.start(binding, now - age)
    assert.deepEqual(h.codes, [null])
    assert.equal(h.calls.length, 0)
    h.clean()
  }
})

test('changed target, reduced validity, revoked rights and preflight transport errors never commit', async () => {
  const changes = [{ keyId: 81 }, { lockId: 56 }, { lockAlias: '别处' }, { keyStatus: 110402 },
    { keyRight: 0 }, { remoteEnable: 0 }, { endDate: grant.expiresAt - 1 }]
  for (const keys of [...changes.map(diff => () => list(diff)), denied]) {
    const h = host({ keys })
    await h.start()
    assert.deepEqual(h.codes, [null])
    assert.equal(h.commits.length + h.posts.length, 0)
    assert.equal(h.store.size, 0)
    h.clean()
  }
})

test('a successful key check cannot outlive a local revocation, rebind or change of target', async () => {
  for (const latest of [null, { binding: 'bb'.repeat(24), grant },
    ...[{ keyId: 27 }, { lockId: 85 }, { clientId: 'other' }, { accessToken: 'other' },
      { expiresAt: now }].map(change => ({ binding, grant: { ...grant, ...change } }))]) {
    const gate = Promise.withResolvers()
    const h = host({ keys: () => gate.promise })
    await h.start()
    assert.equal(h.calls.length, 1)
    h.save(latest)
    gate.resolve(list())
    await flush()
    assert.deepEqual(h.codes, [null])
    assert.equal(h.posts.length + h.commits.length, 0)
    assert.equal(h.store.size, 0)
    h.clean()
  }
})

test('concurrent requests, preflight cancellation, page switch and deadline prevent a second submission', async () => {
  for (const action of ['cancel', 'hidden', 'late', 'timeout']) {
    const gate = Promise.withResolvers()
    const h = host({ keys: () => gate.promise })
    const op = await h.start()
    await h.start()
    assert.equal(h.calls.length, 1)
    assert.deepEqual(h.codes, [null])
    if (action === 'cancel') op.cancel()
    if (action === 'hidden') h.hide()
    if (action === 'late') await h.advance(10000, false)
    if (action === 'timeout') await h.advance(10000)
    gate.resolve(list())
    await flush()
    assert.deepEqual(h.codes, action === 'cancel' ? [null] : [null, null])
    assert.equal(h.posts.length, 0)
    assert.equal(h.store.size, 0)
    assert.equal(h.calls[0].options.signal.aborted, true)
    h.clean()
  }
})

test('cancellation or expiry while reserving never dispatches an unlock', async () => {
  for (const stage of [cooldown, journal]) {
    const gate = Promise.withResolvers()
    const h = host({ afterSet: k => k === stage ? gate.promise : undefined })
    const op = await h.start()
    assert.ok(h.store.has(stage))
    if (stage === cooldown) op.cancel()
    else await h.advance(10000)
    gate.resolve()
    await flush()
    assert.equal(h.posts.length + h.commits.length, 0)
    h.clean()
  }
})

test('storage failures before and after dispatch fail closed', async () => {
  for (const fault of ['get:' + journal, 'get:' + cooldown, 'set:' + cooldown, 'set:' + journal]) {
    const h = host({ fault })
    await h.start()
    assert.deepEqual(h.codes, [null])
    assert.equal(h.posts.length + h.commits.length, 0)
    h.clean()
  }
  const h = host({ fault: 'remove:' + journal })
  await h.start()
  assert.deepEqual(h.codes, [-4])
  assert.equal(await h.api.pendingReceipt(), true)
  h.clean()
})

test('redirect, API failure, malformed response and transport failure all retain the uncertain receipt', async () => {
  const replies = [
    denied, () => Response.json({ errcode: 0 }, { status: 502 }),
    () => ({ status: 200, redirected: true, body: Response.json({ errcode: 0 }).body }),
    () => new Response('PRIVATE invalid JSON'), () => new Response(null, { status: 204 }),
    ...[{}, null, { errcode: '0' }, { errcode: 0.5 }, { errcode: 0, error: 'PRIVATE' },
      { errcode: -3046, errmsg: 'PRIVATE' }].map(value => () => Response.json(value)),
  ]
  for (const unlock of replies) {
    const h = host({ unlock })
    await h.start()
    assert.deepEqual(h.codes, [-4])
    assert.equal(h.posts.length, 1)
    assert.equal(await h.api.pendingReceipt(), true)
    await h.advance(90000)
    await h.start()
    assert.deepEqual(h.codes, [-4, null])
    assert.equal(h.calls.length, 2)
    h.clean()
  }
})

test('post-dispatch timeout or cancellation ignores late success, acknowledgement blocked while busy', async () => {
  for (const action of ['cancel', 'timeout']) {
    const gate = Promise.withResolvers()
    const h = host({ unlock: () => gate.promise })
    const op = await h.start()
    assert.equal(h.posts.length, 1)
    await h.api.acknowledge()
    assert.equal(await h.api.pendingReceipt(), true)
    if (action === 'cancel') op.cancel()
    else {
      await h.advance(19999)
      assert.deepEqual(h.codes, [])
      await h.advance(1)
    }
    assert.equal(h.posts[0].options.signal.aborted, true)
    gate.resolve(Response.json({ errcode: 0 }))
    await flush()
    assert.deepEqual(h.codes, action === 'cancel' ? [] : [-4])
    assert.equal(await h.api.pendingReceipt(), true)
    assert.equal(h.posts.length, 1)
    h.clean()
  }
})

test('the response deadline includes a stalled body even after HTTP 200 headers', async () => {
  let stream
  const h = host({ unlock: () => new Response(new ReadableStream({
    start(controller) { stream = controller },
  })) })
  await h.start()
  assert.equal(h.posts.length, 1)
  await h.advance(20000)
  assert.deepEqual(h.codes, [-4])
  stream.enqueue(new TextEncoder().encode('{"errcode":0}'))
  stream.close()
  await flush()
  assert.deepEqual(h.codes, [-4])
  assert.equal(await h.api.pendingReceipt(), true)
  h.clean()
})

test('receipt persists across restarts until explicit acknowledgement, including malformed local values', async () => {
  for (const pending of [now, false, 0, 'broken']) {
    const h = host({ store: new Map([[journal, pending], [cooldown, now]]), time: now + 90000 })
    assert.equal(await h.api.pendingReceipt(), true)
    await h.start()
    assert.equal(h.calls.length, 0)
    await h.api.acknowledge()
    assert.equal(await h.api.pendingReceipt(), false)
    assert.equal(h.calls.length, 0)
    await h.start()
    assert.deepEqual(h.codes, [null, 1])
    assert.equal(h.posts.length, 1)
    h.clean()
  }
})
