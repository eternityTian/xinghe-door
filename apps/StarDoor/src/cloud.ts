import { crypto, fetch } from 'rapp'

export type Login = {
  clientId: string, clientSecret: string, username: string, password: string, alias: string
}
export type Grant = {
  clientId: string, accessToken: string, expiresAt: number, lockId: number, keyId: number, alias: string
}

type Json = Record<string, unknown>
const origin = 'https://cnapi.ttlock.com'
const token = '/oauth2/token'
const keys = '/v3/key/list'
const online = '/v3/lock/queryElectricQuantity'
const malformed = '通通锁返回数据异常，请稍后重试'
const expired = '授权已过期或无效，请重新验证'
const inaccessible = '未确认联网，请检查网关或 Wi-Fi 锁'
const network = '核验失败，请检查手机网络后重试'
const diagnostics: Record<string, string> = {
  '10000': '请核对国区应用编号',
  '10001': '请核对国区应用编号和密钥',
  '10003': expired, '10004': expired,
  '10007': '请核对通通锁 App 账号和密码',
  '30006': '接口调用次数已达上限', '30007': '本月接口调用次数已达上限',
  '30008': '请使用通通锁中国站账号', '80000': '请检查手机系统时间',
  '-2018': '账号权限不足', '-3046': '该钥匙没有远程开锁权限',
  '-2012': '锁附近没有可用的网关', '-3002': '网关离线', '-3003': '网关正忙',
  '-3034': 'Wi-Fi 锁未配置网络', '-3035': 'Wi-Fi 处于省电模式',
  '-3036': '门锁离线', '-3037': '门锁正忙', '-4043': '该锁不支持此操作',
}

// Only messages created here can cross the UI boundary. A Fetch error can include the whole URL.
export class Problem extends Error {
  constructor(message: string, readonly kind: 'temporary' | 'revoked' | 'invalid' = 'invalid') {
    super(message)
  }
}
// Only an explicit rejection at the sign-in endpoint can restore a submitted form.
export class LoginRejected extends Problem {}

export function safeMessage(error: unknown): string {
  return error instanceof Problem ? error.message : network
}

function check(ok: unknown, message = malformed): asserts ok {
  if (!ok) throw new Problem(message)
}

function object(value: unknown): value is Json {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}

export function integer(value: unknown): number {
  if (typeof value === 'string' && /^-?\d{1,16}$/.test(value)) value = Number(value)
  check(typeof value === 'number' && Number.isSafeInteger(value))
  return value
}

function positive(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0
}

export function credential(value: unknown): value is string {
  return typeof value === 'string' && /^[!-~]{1,1024}$/.test(value)
}

export function validAlias(value: unknown): value is string {
  return typeof value === 'string' && value.length > 0 && value.length <= 128 &&
    value.trim() === value && !/[\x00-\x1f\x7f]/.test(value)
}

export function validGrant(input: unknown): input is Grant {
  return object(input) && Object.keys(input).length === 6 &&
    ['clientId','accessToken','alias','lockId','keyId','expiresAt'].every(k => Object.hasOwn(input, k)) &&
    credential(input.clientId) && credential(input.accessToken) && validAlias(input.alias) &&
    positive(input.lockId) && positive(input.keyId) && positive(input.expiresAt) &&
    input.expiresAt > Date.now()
}

// Return a canonical phone number without rewriting text while an IME is composing.
// A validation message can appear on the phone, so never include the input in it.
function account(input: string) {
  const user = input.trim()
  if (!user) return {value:'', error:'请填写持钥账号的手机号或邮箱'}
  if (user.includes('@') || user.includes('＠')) {
    const valid = user.length <= 254 && /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(user)
    return valid ? {value:user, error:''} : {value:'', error:'请检查邮箱格式，例如 name@example.com'}
  }
  const phone = user.replace(/[０-９]/g, d => String(d.charCodeAt(0) - 0xff10))
    .replace('＋', '+').replace(/[\s()（）\u200b\u200e\u200f‐‑–－-]/g, '')
    .replace(/^\+?86/, '')
  if (!/^\d+$/.test(phone)) return {value:'', error:'请填写大陆手机号或完整邮箱'}
  if (phone.length !== 11) return {value:'', error:'大陆手机号应为 11 位，当前 ' + phone.length + ' 位'}
  if (!/^1[3-9]/.test(phone)) return {value:'', error:'请检查大陆手机号的前两位'}
  return {value:'+86' + phone, error:''}
}

// Use exactly the same validators before clearing the draft and before sending OAuth.
export function validateLogin(form: Login) {
  const user = account(form.username)
  const errors = {
    alias:!form.alias.trim() ? '请填写完整锁别名' : form.alias.trim() !== form.alias ?
      '请去掉锁别名首尾的空格' : validAlias(form.alias) ? '' : '请检查锁别名长度和特殊字符',
    clientId:credential(form.clientId.trim()) ? '' : !form.clientId.trim() ? '请填写应用编号 clientId' :
      '应用编号含空格或不支持的字符',
    clientSecret:credential(form.clientSecret.trim()) ? '' : !form.clientSecret.trim() ? '请填写应用密钥 clientSecret' :
      '应用密钥含空格或不支持的字符',
    username:user.error,
    password:typeof form.password === 'string' && form.password.length > 0 && form.password.length <= 4096 ?
      '' : '请填写通通锁 App 登录密码',
  }
  return {errors, username:user.value}
}

// Fetch has no aggregate response cap in the RApp host. Bound each page including lockData.
export async function readBody(response: Response, signal: AbortSignal): Promise<Json> {
  const reader = response.body?.getReader()
  check(reader)
  const decoder = new TextDecoder('utf-8', {fatal:true})
  let length = 0
  let text = ''
  try {
    while (true) {
      const chunk = await reader.read()
      signal.throwIfAborted()
      if (chunk.done) break
      length += chunk.value.byteLength
      check(length <= 2 * 1024 * 1024)
      text += decoder.decode(chunk.value, {stream:true})
    }
  } catch (error) {
    await reader.cancel().catch(() => {})
    throw error
  } finally { reader.releaseLock() }
  let value: unknown
  try { value = JSON.parse(text + decoder.decode()) }
  catch { throw new Problem(malformed) }
  check(object(value))
  return value
}

async function request(path: typeof token | typeof keys | typeof online,
  params: Record<string, string>, signal: AbortSignal): Promise<Json> {
  signal.throwIfAborted()
  const form = new URLSearchParams(params).toString()
  // Only the documented read-only gateway probe uses a query string. Never follow redirects.
  const query = path === online
  const response = await fetch(origin + path + (query ? '?' + form : ''), {
    redirect:'error', cache:'no-store', credentials:'omit', signal,
    method:query ? 'GET' : 'POST',
    headers:query ? {Accept:'application/json'} :
      {Accept:'application/json', 'Content-Type':'application/x-www-form-urlencoded'},
    body:query ? undefined : form,
  }).catch(() => { throw new Problem(network, 'temporary') })
  const denied = response.status === 401 || response.status === 403
  const denial = () => path === token ? new LoginRejected('请核对通通锁账号、密码和应用凭据') :
    new Problem(expired, 'revoked')
  const data = await readBody(response, signal).catch(error => {
    if (denied) throw denial()
    if (response.status >= 500 || response.status === 429) throw new Problem(network, 'temporary')
    throw error
  })
  const code = 'errcode' in data ? integer(data.errcode) : 0
  if (code !== 0) {
    const hint = diagnostics[code] ?? '通通锁请求未通过'
    if (path === token && response.status < 500 && response.status !== 429 &&
        [10000,10001,10007,30008].includes(code)) throw new LoginRejected(hint + '（' + code + '）')
    if (denied && path === token) throw denial()
    const kind = [10000,10001,10003,10004,10007,20002,-1003,-1008,-2018,-2025].includes(code) ? 'revoked' :
      [30006,30007,90000].includes(code) ? 'temporary' : 'invalid'
    throw new Problem(Math.abs(code) <= 99999 ? hint + '（' + code + '）' : hint, kind)
  }
  if (denied) throw denial()
  if (path === token && [200,400].includes(response.status) &&
      (data.error === 'invalid_grant' || data.error === 'invalid_client')) throw denial()
  if (response.status >= 500 || response.status === 429) throw new Problem(network, 'temporary')
  check(response.status === 200 && !response.redirected && !('error' in data))
  return data
}

export function checkKeyType(row: Json) {
  check((!('keyType' in row) || integer(row.keyType) === 0) &&
    !['weekDays','startDay','endDay','cycleConfig','cycles','cycleType','recurring',
      'recurringInfo','startTime','endTime'].some(k => k in row), '暂不支持循环或特殊钥匙')
}

function permitted(row: Json) {
  check(integer(row.keyStatus) === 110401, '电子钥匙状态异常')
  const owner = integer(row.userType) === 110301
  check(owner || (integer(row.userType) === 110302 && integer(row.keyRight) === 1), '需要管理员或授权管理员钥匙')
  check(integer(row.remoteEnable) === 1, '该钥匙未开启远程权限，请联系管理员核对')
  checkKeyType(row)
  const start = integer(row.startDate)
  const end = integer(row.endDate)
  const permanentOwner = owner && start === 0 && end === 0
  check(permanentOwner || (start > 0 && start <= Date.now() && Date.now() < end), '需要有效期内的电子钥匙')
  const lockId = integer(row.lockId)
  check(positive(lockId))
  return {lockId, until:permanentOwner ? Number.MAX_SAFE_INTEGER : end}
}

export type Ticket = Pick<Grant,'clientId'|'accessToken'|'alias'|'expiresAt'>

// lockAlias is a fuzzy filter. Verify every page and reject ambiguous exact matches.
export async function selectKey<T>(session: Ticket, signal: AbortSignal,
  parse: (row: Json, keyId: number) => T): Promise<T> {
  const {clientId, accessToken, alias, expiresAt} = session
  const seen = new Set<number>()
  let count = -1
  let size = 20
  let match: T | undefined
  for (let n = 1; ; n++) {
    check(Date.now() < expiresAt, expired)
    const page = await request(keys, {clientId, accessToken, lockAlias:alias, pageNo:String(n),
      pageSize:String(size), date:String(Date.now())}, signal)
    const total = integer(page.total)
    const per = integer(page.pageSize)
    const pages = integer(page.pages)
    check(integer(page.pageNo) === n && per > 0 && per <= 1000 && total >= 0 &&
      (pages === Math.ceil(total / per) || (total === 0 && pages === 1)) && pages <= 100 &&
      (n === 1 || (count === total && size === per)) && Array.isArray(page.list) &&
      page.list.length === Math.min(per, total - seen.size))
    size = per
    count = total
    for (const row of page.list) {
      check(object(row))
      const keyId = integer(row.keyId)
      check(positive(keyId) && !seen.has(keyId))
      seen.add(keyId)
      if (row.lockAlias !== alias) continue
      if (match !== undefined) throw new Problem('存在多把同名钥匙，请设置唯一的锁别名','revoked')
      match = parse(row,keyId)
    }
    if (n >= pages) break
  }
  if (match === undefined) throw new Problem('未找到完全匹配的锁，请核对锁别名','revoked')
  return match
}

async function target(session: Ticket, signal: AbortSignal): Promise<Grant> {
  const match = await selectKey(session, signal, (row,keyId) => {
    const {lockId, until} = permitted(row)
    return {...session,lockId,keyId,expiresAt:Math.min(session.expiresAt,until)}
  })
  check(validGrant(match), expired)
  return match
}

function sanitized(error: unknown, signal: AbortSignal): Problem {
  if (!signal.aborted && error instanceof LoginRejected) return error
  return new Problem(signal.aborted ? '核验已取消或超时' : safeMessage(error))
}

export async function authenticate(form: Login, signal: AbortSignal): Promise<Ticket> {
  try {
    signal.throwIfAborted()
    const clientId = form.clientId.trim()
    const clientSecret = form.clientSecret.trim()
    const {username, errors} = validateLogin(form)
    for (const message of Object.values(errors)) check(!message, message)
    const alias = form.alias
    // Required by the CN OAuth2 password grant. Preserve password whitespace and UTF-8.
    const password = crypto.createHash('md5').update(form.password, 'utf8').digest('hex')
    check(/^[a-f0-9]{32}$/.test(password))
    const now = Date.now()
    const login = await request(token, {clientId, clientSecret, username, password}, signal)
    const accessToken = login.access_token
    const expiresAt = now + integer(login.expires_in) * 1000
    check(credential(accessToken) && positive(expiresAt) && expiresAt > now)
    return {clientId, accessToken, alias, expiresAt}
  } catch (error) { throw sanitized(error, signal) }
}

export async function probe(form: Login, signal: AbortSignal): Promise<Grant> {
  try {
    const session = await authenticate(form, signal)
    const grant = await target(session, signal)
    const {clientId, accessToken} = session
    const result = await request(online, {clientId, accessToken, lockId:String(grant.lockId),
      date:String(Date.now())}, signal)
    const level = result.electricQuantity
    check(typeof level === 'number' && Number.isInteger(level) && level >= 0 && level <= 100, inaccessible)
    check(validGrant(grant), expired)
    signal.throwIfAborted()
    return grant
  } catch (error) { throw sanitized(error, signal) }
}

export async function recheck(grant: Grant, signal: AbortSignal): Promise<void> {
  try {
    check(validGrant(grant), expired)
    const snapshot = {...grant}
    const current = await target(snapshot, signal)
    signal.throwIfAborted()
    check(current.lockId === snapshot.lockId && current.keyId === snapshot.keyId,
      '锁或电子钥匙已变更，请重新验证')
    // The caller checks the original deadline immediately before use. Never retain a later one.
    check(current.expiresAt === snapshot.expiresAt, '钥匙有效期已缩短，请重新验证')
    check(validGrant(grant) && (Object.keys(snapshot) as (keyof Grant)[]).every(k => grant[k] === snapshot[k]),
      expired)
  } catch (error) { throw sanitized(error, signal) }
}
