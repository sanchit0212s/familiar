// Familiar relay: a dumb pipe that lets an agent on the internet reach a phone
// that only makes outbound connections. It never reads or stores what passes
// through; requests wait in memory until the phone collects them.
//
//   agent  --POST /mcp (Bearer token)-->  relay  <--GET /phone/poll--  phone
//   agent  <-------- reply -------------  relay  <--POST /phone/reply- phone
//
// Run: node server.mjs   (PORT, default 8787)
// Optional: FAMILIAR_TOKENS=tokenA,tokenB limits the relay to those phones.
import http from 'node:http'
import crypto from 'node:crypto'

const PORT = Number(process.env.PORT || 8787)
const ALLOWED = (process.env.FAMILIAR_TOKENS || '').split(',').map(s => s.trim()).filter(Boolean)
const POLL_MS = 25_000        // how long a phone's poll is held open
const REPLY_MS = 180_000      // how long an agent waits for the phone's answer
const ONLINE_MS = 45_000      // a phone not seen for this long counts as offline
const MAX_BODY = 32 * 1024 * 1024

/** token -> { queue: [{id, body}], inflight: Map(id -> item), waiter: fn|null, lastSeen: ms } */
const channels = new Map()
/** request id -> { token, resolve, timer } */
const pending = new Map()

function channel(token) {
  let c = channels.get(token)
  if (!c) { c = { queue: [], inflight: new Map(), waiter: null, lastSeen: 0 }; channels.set(token, c) }
  return c
}

function tokenOf(req, pathToken) {
  const header = req.headers.authorization || ''
  const token = header.startsWith('Bearer ') ? header.slice(7).trim() : pathToken
  if (!token || token.length < 16) return null
  if (ALLOWED.length && !ALLOWED.includes(token)) return null
  return token
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = []
    let size = 0
    req.on('data', c => {
      size += c.length
      if (size > MAX_BODY) { reject(new Error('too large')); req.destroy() } else chunks.push(c)
    })
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')))
    req.on('error', reject)
  })
}

function send(res, status, body, type = 'application/json') {
  res.writeHead(status, { 'Content-Type': type })
  res.end(body)
}

function rpcError(body, message) {
  let id = null
  try { const parsed = JSON.parse(body); if (!Array.isArray(parsed)) id = parsed.id ?? null } catch {}
  return JSON.stringify({ jsonrpc: '2.0', id, error: { code: -32000, message } })
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://x')
    const path = url.pathname

    if (path === '/health') return send(res, 200, 'ok', 'text/plain')

    // Phone side -----------------------------------------------------------
    if (path === '/phone/poll' && req.method === 'GET') {
      const token = tokenOf(req)
      if (!token) return send(res, 401, '{"error":"unauthorized"}')
      const c = channel(token)
      c.lastSeen = Date.now()
      // The phone names the requests it has received; anything handed over but never
      // acknowledged was lost on a dead connection and is handed over again.
      for (const id of (url.searchParams.get('ack') || '').split(',')) c.inflight.delete(id)
      for (const [id, item] of c.inflight) {
        if (!pending.has(id)) { c.inflight.delete(id); continue }
        return send(res, 200, JSON.stringify(item))
      }
      // Requests whose agent has stopped waiting must never reach the phone late.
      while (c.queue.length && !pending.has(c.queue[0].id)) c.queue.shift()
      if (c.queue.length) {
        const item = c.queue.shift()
        c.inflight.set(item.id, item)
        return send(res, 200, JSON.stringify(item))
      }
      const hold = Math.min(POLL_MS, Math.max(0, Number(url.searchParams.get('hold') ?? POLL_MS / 1000) * 1000))
      if (!hold) { res.writeHead(204); return res.end() }
      if (c.waiter) c.waiter(null) // a newer poll replaces an older one
      const timer = setTimeout(() => { c.waiter = null; c.lastSeen = Date.now(); res.writeHead(204); res.end() }, hold)
      c.waiter = item => {
        clearTimeout(timer)
        c.waiter = null
        c.lastSeen = Date.now()
        if (item) { c.inflight.set(item.id, item); send(res, 200, JSON.stringify(item)) } else { res.writeHead(204); res.end() }
      }
      req.on('close', () => { if (!res.writableEnded) { clearTimeout(timer); c.waiter = null } })
      return
    }

    if (path === '/phone/reply' && req.method === 'POST') {
      const token = tokenOf(req)
      if (!token) return send(res, 401, '{"error":"unauthorized"}')
      const { id, body } = JSON.parse(await readBody(req))
      const waiting = pending.get(id)
      if (!waiting || waiting.token !== token) return send(res, 404, '{"error":"no such request"}')
      pending.delete(id)
      channel(token).inflight.delete(id)
      clearTimeout(waiting.timer)
      waiting.resolve(body)
      return send(res, 200, '{"ok":true}')
    }

    // Agent side -----------------------------------------------------------
    if (path === '/mcp' || path.startsWith('/mcp/')) {
      const token = tokenOf(req, path.startsWith('/mcp/') ? path.slice(5) : null)
      if (!token) return send(res, 401, '{"error":"unauthorized"}')
      if (req.method !== 'POST') { res.writeHead(405, { Allow: 'POST' }); return res.end() }
      const body = await readBody(req)
      const c = channel(token)
      if (Date.now() - c.lastSeen > ONLINE_MS && !c.waiter) {
        return send(res, 200, rpcError(body, 'The phone is not connected to the relay right now.'))
      }
      const id = crypto.randomUUID()
      const reply = await new Promise(resolve => {
        const forget = () => {
          pending.delete(id)
          c.inflight.delete(id)
          const at = c.queue.findIndex(q => q.id === id)
          if (at >= 0) c.queue.splice(at, 1)
        }
        const timer = setTimeout(() => {
          forget()
          resolve(rpcError(body, 'The phone did not answer in time.'))
        }, REPLY_MS)
        // An agent that hangs up no longer wants this done.
        res.on('close', () => { if (!res.writableEnded && pending.has(id)) { clearTimeout(timer); forget() } })
        pending.set(id, { token, resolve, timer })
        const item = { id, body }
        if (c.waiter) c.waiter(item); else c.queue.push(item)
      })
      if (reply === null) { res.writeHead(202); return res.end() }
      return send(res, 200, reply)
    }

    send(res, 404, 'not found', 'text/plain')
  } catch (e) {
    if (!res.headersSent) send(res, 500, '{"error":"relay error"}')
  }
})

server.listen(PORT, () => console.log(`familiar relay listening on :${PORT}`))
