import { AbortController, fetch, storage, type Timeout } from 'rapp'
import { readBody, recheck, safeMessage, validGrant } from './cloud'
import { coolingDown, markCommit } from './door'
import { readGrant } from './vault'

const journal = 'door.remoteReceipt.v1'
const lastSuccess = 'door.remoteSuccess.v1'
const unknown = '请现场核查，切勿重复提交'
let busy = false

// Reserve before POST. An interrupted app must not silently repeat an uncertain command.
export async function pendingReceipt() {
  return (await storage.get(journal)) !== null
}
export async function acknowledge() {
  if (!busy) await storage.remove(journal)
}

export async function recentRemote(): Promise<string> {
  const pending = await storage.get(journal)
  const timestamp = pending ?? await storage.get(lastSuccess)
  if (typeof timestamp !== 'number' || !Number.isSafeInteger(timestamp) ||
    timestamp < 1 || timestamp > 8640000000000000) return ''
  const d = new Date(timestamp)
  const two = (n: number) => String(n).padStart(2, '0')
  const when = d.getFullYear() + '-' + two(d.getMonth()+1) + '-' + two(d.getDate()) +
    ' ' + two(d.getHours()) + ':' + two(d.getMinutes()) + ':' + two(d.getSeconds())
  return (pending === null ? '上次网络成功回执  ' : '网络结果待核实  ') + when
}

export function remoteRequest(binding: string, allowed: () => boolean, committed: () => void,
  done: (code: number | null, detail: string) => void, issuedAt: number) {
  if (busy) {
    void Promise.resolve().then(() => done(null, '已有网络请求'))
    return {cancel() {}}
  }
  busy = true
  const controller = new AbortController()
  const {signal} = controller
  let sent = false
  let ended = false
  let timer: Timeout
  function cancel() {
    if (ended) return
    ended = true
    clearTimeout(timer)
    controller.abort()
  }
  function finish(code: number | null, message: string) {
    if (ended) return
    cancel()
    done(code, message)
  }
  function timeout() {
    if (sent) finish(-4, unknown)
    else finish(null, '网络核验超时')
  }
  function current() {
    const age = Date.now() - issuedAt
    if (age < 0 || age >= 10000) timeout()
    if (!ended && !allowed()) finish(null, '页面已切换')
    return !ended
  }
  async function run() {
    if (!current()) return
    if (!binding || await pendingReceipt()) return finish(null, '请先在手机核实上次结果')
    const saved = await readGrant()
    if (!saved || saved.binding !== binding || !validGrant(saved.grant))
      return finish(null, '请在手机重新验证网络授权')
    const {grant} = saved
    if (!current()) return
    await recheck(grant, signal)
    if (!current()) return
    const latest = await readGrant()
    if (!current()) return
    if (!latest || latest.binding !== binding || !validGrant(latest.grant) ||
      latest.grant.keyId !== grant.keyId || latest.grant.lockId !== grant.lockId ||
      latest.grant.clientId !== grant.clientId || latest.grant.accessToken !== grant.accessToken)
      return finish(null, '授权已变更，请重新验证')
    if (await coolingDown()) return finish(null, '操作过快，请核实门状态')
    if (!current()) return
    await markCommit()
    if (!current()) return
    await storage.set(journal, Date.now())
    if (!current()) return
    if (!validGrant(grant)) return finish(null, '授权到期，请重新验证')
    const body = new URLSearchParams({
      clientId:grant.clientId, accessToken:grant.accessToken,
      lockId:String(grant.lockId), date:String(Date.now()),
    }).toString()
    sent = true
    clearTimeout(timer)
    timer = setTimeout(timeout, 20000)
    committed()
    const response = await fetch('https://cnapi.ttlock.com/v3/lock/unlock', {
      method:'POST', body, headers:{'Content-Type':'application/x-www-form-urlencoded'},
      signal, redirect:'error', credentials:'omit', cache:'no-store',
    })
    if (ended) return
    if (response.status !== 200 || response.redirected) return finish(-4, unknown)
    const data: unknown = await readBody(response, signal)
    if (ended) return
    if (!data || typeof data !== 'object' || !('errcode' in data) ||
      typeof data.errcode !== 'number' || !Number.isSafeInteger(data.errcode) || 'error' in data)
      return finish(-4, unknown)
    if (data.errcode !== 0) {
      const code = Math.abs(data.errcode) <= 99999 ? ' ' + data.errcode : ''
      return finish(-4, '云端返回' + code + '，请现场核实')
    }
    await storage.set(lastSuccess, Date.now())
    await storage.remove(journal)
    finish(1, '通通锁已回执，请核实门状态')
  }
  timer = setTimeout(timeout, 10000)
  void run().catch(error => {
    if (sent) finish(-4, unknown)
    else finish(null, safeMessage(error))
  }).finally(() => { busy = false })
  return {cancel}
}
