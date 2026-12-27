import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { randomBytes } from 'node:crypto'
import * as chacha from '@noble/ciphers/chacha.js'
import ts from 'typescript'

const compile = name => ts.transpileModule(readFileSync(new URL('../src/' + name + '.ts', import.meta.url), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText
const vaultCode = compile('vault'), cloudCode = compile('cloud')
const grant = {
  clientId: 'mock-public', accessToken: 'mock-token', expiresAt: 1800000000000,
  lockId: 42, keyId: 33, alias: '测试门',
}
const failure = () => { throw new Error('private SDK diagnostics') }

function host(state = { disk: new Map(), storage: new Map() }) {
  const cloud = {}, api = {}, faults = new Set(), logs = []
  const check = method => { if (faults.has(method)) failure() }
  const sdk = {
    Buffer, TextEncoder, TextDecoder,
    crypto: { randomBytes(size) { check('random'); return randomBytes(size) } },
    files: { promises: {
      async writeFileAtomic(path, data) { check('write'); state.disk.set(path, Buffer.from(data)) },
      async readFile(path) {
        check('read')
        if (!state.disk.has(path)) failure()
        return Buffer.from(state.disk.get(path))
      },
      async rm(path, options) {
        check('rm')
        assert.equal(options.force, true)
        state.disk.delete(path)
      },
    } },
    storage: {
      async get(k) { check('get'); return state.storage.get(k) ?? null },
      async set(k, v) { check('set'); state.storage.set(k, v); check('afterSet') },
      async remove(k) { check('remove'); state.storage.delete(k) },
    },
  }
  const log = (...args) => logs.push(args)
  const context = {
    console: { log, info: log, warn: log, error: log, debug: log },
    Date: { now: () => state.now ?? 1700000000000 },
    require(name) {
      if (name === 'rapp') return sdk
      if (name === './cloud') return cloud
      assert.equal(name, '@noble/ciphers/chacha.js')
      return chacha
    },
  }
  runInNewContext(cloudCode, { ...context, exports: cloud })
  runInNewContext(vaultCode, { ...context, exports: api })
  return { api, state, faults, sdk, logs }
}

test('storage contains only a nonce and ciphertext, a restart recovers the exact grant', async () => {
  const { api, state, logs } = host()
  assert.equal(await api.readGrant(), null)
  const binding = await api.sealGrant(grant)
  assert.match(binding, /^[0-9a-f]{48}$/)
  assert.equal(state.storage.size, 1)
  assert.equal(state.disk.size, 1)
  const [key] = state.disk.values()
  const [record] = state.storage.values()
  assert.equal(key.length, 32)
  assert.match(record, /^[0-9a-f]{48}\.[0-9a-f]+$/)
  assert.equal(record.includes(key.toString('hex')), false)
  assert.deepEqual(structuredClone(await host(state).api.readGrant()), { grant, binding })
  assert.equal(await host({ ...state, disk: new Map() }).api.readGrant(), null)
  assert.equal(await host({ ...state, storage: new Map() }).api.readGrant(), null)
  state.now = grant.expiresAt
  assert.equal(await api.readGrant(), null)
  assert.equal(logs.length, 0)
})

test('replacement rotates both values and rejects an earlier ciphertext, key or malformed record', async () => {
  const { api, state } = host()
  const first = await api.sealGrant(grant)
  const [[path, oldKey]] = state.disk
  const [[slot, oldRecord]] = state.storage
  const second = await api.sealGrant(grant)
  assert.notEqual(first, second)
  const record = state.storage.get(slot), key = state.disk.get(path)
  assert.notDeepEqual(oldKey, key)
  for (const bad of [oldRecord, first + record.slice(48), record.slice(0, -2), record + '00',
    'f'.repeat(20000), { ...grant }, JSON.stringify(grant), '', null]) {
    state.storage.set(slot, bad)
    assert.equal(await api.readGrant(), null)
  }
  state.storage.set(slot, record)
  for (const bad of [oldKey, Buffer.alloc(31), Buffer.alloc(33)]) {
    state.disk.set(path, bad)
    assert.equal(await api.readGrant(), null)
  }
  state.disk.set(path, key)
  assert.equal((await api.readGrant()).binding, second)
})

test('expired, malformed and extra credentials are never accepted', async () => {
  const { api, state } = host()
  for (const bad of [{ expiresAt: 1 }, { lockId: -1 }, { password: 'unused' }, { accessToken: '' }]) {
    await assert.rejects(api.sealGrant({ ...grant, ...bad }), /^Error: 无法安全保存授权/)
    assert.equal(state.disk.size + state.storage.size, 0)
  }
})

test('failed replacement never falls back to the old grant or exposes SDK errors', async () => {
  for (const failure of ['random', 'remove', 'write', 'set', 'afterSet', 'get', 'read']) {
    const { api, state, faults, logs } = host()
    await api.sealGrant(grant)
    faults.add(failure)
    await assert.rejects(api.sealGrant({ ...grant, lockId: 19 }), /^Error: 无法安全保存授权，请重新验证$/)
    faults.clear()
    assert.equal(await api.readGrant(), null)
    assert.equal(await host(state).api.readGrant(), null)
    assert.equal(logs.length, 0)
  }
})

test('clear attempts both deletions, blocks even on failure, can be retried', async () => {
  for (const failed of [['rm'], ['remove'], ['rm', 'remove'], ['rm', 'remove', 'set']]) {
    const { api, state, faults } = host()
    await api.sealGrant(grant)
    failed.forEach(f => faults.add(f))
    await assert.rejects(api.clearGrant(), /^Error: 未能完整清除本机授权/)
    faults.clear()
    assert.equal(await api.readGrant(), null)
    assert.equal(await host(state).api.readGrant(), null)
    await api.clearGrant()
    await api.clearGrant()
    assert.equal(state.disk.size + state.storage.size, 0)
  }
})

test('a revocation supersedes reads and saves still in progress', async () => {
  const { api, state, sdk } = host()
  await api.sealGrant(grant)
  const reading = api.readGrant()
  await api.clearGrant()
  assert.equal(await reading, null)
  const started = Promise.withResolvers(), release = Promise.withResolvers()
  const write = sdk.files.promises.writeFileAtomic
  sdk.files.promises.writeFileAtomic = async (...args) => {
    started.resolve()
    await release.promise
    await write(...args)
  }
  const saving = api.sealGrant(grant)
  await started.promise
  const clearing = api.clearGrant()
  release.resolve()
  await assert.rejects(saving)
  await clearing
  assert.equal(state.disk.size + state.storage.size, 0)
})
