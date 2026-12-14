// Familiar relay for Vercel. Same three endpoints as ../relay/server.mjs, but with no
// memory of its own: separate requests may land on separate instances, so requests wait
// in a Vercel Queue and answers wait in the Runtime Cache until the other side collects them.
//
//   agent  POST /mcp (or /mcp/<key>)  -> queued for the phone, then waits for the answer
//   phone  GET  /phone/poll           -> takes the next queued request
//   phone  POST /phone/reply          -> stores the answer for the waiting agent
//
// An idle phone is told to check back every few seconds instead of holding a request
// open around the clock, which keeps this inside a free plan.
import crypto from 'node:crypto'
import { getCache } from '@vercel/functions'
import { PollingQueueClient } from '@vercel/queue'

const REGION = process.env.VERCEL_REGION || 'iad1'
const STORE = process.env.FAMILIAR_STORE || 'queue' // 'queue' or 'cache' for the request mailbox
const ALLOWED = (process.env.FAMILIAR_TOKENS || '').split(',').map(s => s.trim()).filter(Boolean)
const IDLE_MS = 8000          // how long an idle phone stays away between checks
const HOT_SECONDS = 180       // after an agent request, the phone long-polls for this long
const REPLY_MS = 170_000      // how long an agent waits for the phone's answer
const ONLINE_SECONDS = 60     // a phone not seen for this long counts as offline
const MAX_REPLY = 1_900_000   // the cache drops larger items silently, so refuse them loudly

const cache = getCache({ namespace: 'familiar' })
let queueClient
const queue = () => (queueClient ??= new PollingQueueClient({ region: REGION }))
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const channelOf = token => crypto.createHash('sha256').update(token).digest('hex').slice(0, 24)

function json(status, value, headers = {}) {
  return new Response(typeof value === 'string' ? value : JSON.stringify(value), {
    status, headers: { 'Content-Type': 'application/json', ...headers },
  })
}

function tokenOf(request, pathKey) {
  const header = request.headers.get('authorization') || ''
  const token = header.startsWith('Bearer ') ? header.slice(7).trim() : pathKey
  if (!token || token.length < 16) return null
  if (ALLOWED.length && !ALLOWED.includes(token)) return null
  return token
}

function rpcError(body, message) {
  let id = null
  try { const parsed = JSON.parse(body); if (!Array.isArray(parsed)) id = parsed.id ?? null } catch {}
  return JSON.stringify({ jsonrpc: '2.0', id, error: { code: -32000, message } })
}

// ---- the request mailbox ----------------------------------------------------

async function enqueue(channel, item, store = STORE) {
  if (store === 'queue') {
    await queue().send(`familiar-req-${channel}`, item, { retentionSeconds: 300 })
  } else {
    const key = `req:${channel}`
    const list = (await cache.get(key)) || []
    list.push(item)
    await cache.set(key, list, { ttl: 180 })
  }
}

/** Takes the next request that an agent is still waiting on, or null. */
async function dequeue(channel, store = STORE) {
  for (let i = 0; i < 5; i++) {
    let item = null
    if (store === 'queue') {
      await queue().receive(`familiar-req-${channel}`, 'phone', async message => { item = message }, { limit: 1, visibilityTimeoutSeconds: 30 })
    } else {
      const key = `req:${channel}`
      const list = (await cache.get(key)) || []
      if (list.length) { item = list.shift(); await cache.set(key, list, { ttl: 180 }) }
    }
    if (!item) return null
    // A request whose agent has stopped waiting must never reach the phone late.
    if (Date.now() - item.at < REPLY_MS) return item
  }
  return null
}

const SUPPORTED = ['2025-11-25', '2025-06-18', '2025-03-26', '2024-11-05']

/** Returns a JSON-RPC reply for messages the relay answers itself, null for notifications, or undefined. */
function answerLocally(body) {
  let message
  try { message = JSON.parse(body) } catch { return undefined }
  if (!message || Array.isArray(message) || typeof message.method !== 'string') return undefined
  if (message.method.startsWith('notifications/')) return null
  if (message.method === 'ping') return JSON.stringify({ jsonrpc: '2.0', id: message.id ?? null, result: {} })
  if (message.method === 'initialize') {
    const asked = message.params?.protocolVersion
    return JSON.stringify({
      jsonrpc: '2.0', id: message.id ?? null,
      result: {
        protocolVersion: SUPPORTED.includes(asked) ? asked : SUPPORTED[0],
        capabilities: { tools: { listChanged: false } },
        serverInfo: { name: 'familiar-phone', version: '0.1.0' },
        instructions: 'This server is a real Android phone. Start with the screenshot tool; act on elements by their number.',
      },
    })
  }
  return undefined
}

/** Puts the caller's request id on a stored reply. */
function withId(stored, body) {
  try { const reply = JSON.parse(stored); reply.id = JSON.parse(body).id ?? null; return JSON.stringify(reply) } catch { return stored }
}

// ---- endpoints ----------------------------------------------------------------

async function poll(request, url) {
  const token = tokenOf(request)
  if (!token) return json(401, { error: 'unauthorized' })
  const channel = channelOf(token)
  await cache.set(`seen:${channel}`, Date.now(), { ttl: ONLINE_SECONDS })
  const hold = Math.min(20, Math.max(0, Number(url.searchParams.get('hold') ?? 20))) * 1000
  const started = Date.now()
  while (true) {
    const item = await dequeue(channel)
    if (item) return json(200, { id: item.id, body: item.body })
    const hot = await cache.get(`hot:${channel}`)
    if (!hot) return new Response(null, { status: 204, headers: { 'X-Familiar-Idle-Ms': String(IDLE_MS) } })
    if (Date.now() - started >= hold) return new Response(null, { status: 204 })
    await sleep(500)
  }
}

async function reply(request) {
  const token = tokenOf(request)
  if (!token) return json(401, { error: 'unauthorized' })
  const text = await request.text()
  if (text.length > MAX_REPLY) return json(413, { error: 'too large' })
  const { id, body } = JSON.parse(text)
  await cache.set(`rep:${id}`, { channel: channelOf(token), body }, { ttl: 200 })
  return json(200, { ok: true })
}

async function mcp(request, url) {
  const token = tokenOf(request, url.searchParams.get('key'))
  if (!token) return json(401, { error: 'unauthorized' })
  if (request.method !== 'POST') return new Response(null, { status: 405, headers: { Allow: 'POST' } })  // no server-sent stream
  const body = await request.text()
  const channel = channelOf(token)
  // The handshake is answered here, so a connector can be added (and checked) even while
  // the phone is briefly unreachable. Everything else goes to the phone.
  const local = answerLocally(body)
  if (local !== undefined) return local === null ? new Response(null, { status: 202 }) : json(200, local)
  const seen = await cache.get(`seen:${channel}`)
  if (!seen) {
    let method = null
    try { method = JSON.parse(body).method } catch {}
    if (method === 'tools/list') {
      const known = await cache.get(`tools:${channel}`)
      if (known) return json(200, withId(known, body))
    }
    return json(200, rpcError(body, 'The phone is not connected right now. It may be off, offline, or have Familiar switched off.'))
  }
  await cache.set(`hot:${channel}`, Date.now(), { ttl: HOT_SECONDS })
  const id = crypto.randomUUID()
  await enqueue(channel, { id, body, at: Date.now() })
  const started = Date.now()
  while (Date.now() - started < REPLY_MS) {
    const answer = await cache.get(`rep:${id}`)
    if (answer && answer.channel === channel) {
      if (answer.body === null || answer.body === undefined) return new Response(null, { status: 202 })
      // Remember the phone's tool list, so it can be shown while the phone is away.
      try { if (JSON.parse(body).method === 'tools/list' && JSON.parse(answer.body).result) await cache.set(`tools:${channel}`, answer.body, { ttl: 2592000 }) } catch {}
      return json(200, answer.body)
    }
    await sleep(Date.now() - started < 3000 ? 150 : 300)
  }
  return json(200, rpcError(body, 'The phone did not answer in time.'))
}

/** Exercises the storage this relay depends on, so a deploy can be checked from a browser. */
async function selftest(url) {
  const report = { region: REGION, store: STORE, instance: crypto.randomUUID().slice(0, 8) }
  for (const store of ['queue', 'cache']) {
    const channel = `selftest${crypto.randomUUID().replace(/-/g, '').slice(0, 12)}`
    const t0 = Date.now()
    try {
      const empty = await dequeue(channel, store)
      const tEmpty = Date.now()
      await enqueue(channel, { id: 'a', body: 'x'.repeat(Number(url.searchParams.get('size') || 1000)), at: Date.now() }, store)
      await enqueue(channel, { id: 'b', body: 'second', at: Date.now() }, store)
      const tSent = Date.now()
      let first = null
      for (let i = 0; i < 20 && !first; i++) { first = await dequeue(channel, store); if (!first) await sleep(250) }
      const tFirst = Date.now()
      let second = null
      for (let i = 0; i < 20 && !second; i++) { second = await dequeue(channel, store); if (!second) await sleep(250) }
      const after = await dequeue(channel, store)
      report[store] = {
        ok: empty === null && first?.id === 'a' && second?.id === 'b' && after === null,
        emptyWasNull: empty === null, first: first?.id ?? null, second: second?.id ?? null, afterWasNull: after === null,
        ms: { emptyReceive: tEmpty - t0, twoSends: tSent - tEmpty, firstReceive: tFirst - tSent, total: Date.now() - t0 },
      }
    } catch (e) {
      report[store] = { ok: false, error: String(e?.message || e).slice(0, 400) }
    }
  }
  try {
    const key = `selftest:${crypto.randomUUID()}`
    const t0 = Date.now()
    await cache.set(key, { body: 'y'.repeat(300_000) }, { ttl: 60 })
    const back = await cache.get(key)
    report.cacheReply = { ok: back?.body?.length === 300_000, ms: Date.now() - t0 }
  } catch (e) {
    report.cacheReply = { ok: false, error: String(e?.message || e).slice(0, 400) }
  }
  return json(200, report)
}

export default {
  async fetch(request) {
    const url = new URL(request.url)
    try {
      switch (url.searchParams.get('op')) {
        case 'health': return new Response('ok', { headers: { 'Content-Type': 'text/plain' } })
        case 'poll': return await poll(request, url)
        case 'reply': return await reply(request)
        case 'mcp': return await mcp(request, url)
        case 'selftest': return await selftest(url)
        default: return new Response('not found', { status: 404 })
      }
    } catch (e) {
      return json(500, { error: 'relay error', detail: String(e?.message || e).slice(0, 300) })
    }
  },
}
