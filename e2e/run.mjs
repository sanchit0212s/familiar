// Drives a running phone (or emulator) through Familiar's own MCP server, the way
// an agent would, and checks that each ability really works on the device.
//   FAMILIAR_URL (default http://127.0.0.1:8765/mcp), FAMILIAR_TOKEN, OUT (folder for pictures)
import fs from 'node:fs'

const URL_ = process.env.FAMILIAR_URL || 'http://127.0.0.1:8765/mcp'
const TOKEN = process.env.FAMILIAR_TOKEN
const OUT = process.env.OUT || 'out'
fs.mkdirSync(OUT, { recursive: true })

let nextId = 1
const failures = []
const transcript = []
let shot = 0

async function rpc(method, params) {
  const res = await fetch(URL_, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream', Authorization: `Bearer ${TOKEN}` },
    body: JSON.stringify({ jsonrpc: '2.0', id: nextId++, method, params }),
  })
  if (!res.ok) throw new Error(`HTTP ${res.status} for ${method}`)
  const body = await res.json()
  if (body.error) throw new Error(`${method}: ${body.error.message}`)
  return body.result
}

/** Calls a tool; returns { text, image, isError } and saves any picture. */
async function tool(name, args = {}, label = name) {
  const started = Date.now()
  const result = await rpc('tools/call', { name, arguments: args })
  const text = result.content.filter(c => c.type === 'text').map(c => c.text).join('\n')
  const image = result.content.find(c => c.type === 'image')
  let file = null
  if (image) {
    file = `${String(++shot).padStart(2, '0')}-${label.replace(/[^a-z0-9]+/gi, '-')}.jpg`
    fs.writeFileSync(`${OUT}/${file}`, Buffer.from(image.data, 'base64'))
  }
  transcript.push(`\n=== ${name} ${JSON.stringify(args)}  (${Date.now() - started} ms)${result.isError ? '  ERROR' : ''}${file ? `  -> ${file}` : ''}\n${text}`)
  return { text, image, isError: result.isError }
}

function check(name, condition, detail = '') {
  const line = `${condition ? 'PASS' : 'FAIL'}  ${name}${condition ? '' : `  -- ${detail}`}`
  console.log(line)
  transcript.push(line)
  if (!condition) failures.push(name)
}

/** Finds the number of the first listed element whose line matches. */
function find(text, pattern) {
  for (const line of text.split('\n')) {
    const m = line.match(/^\[(\d+)\] /)
    if (m && pattern.test(line)) return Number(m[1])
  }
  return null
}

async function step(name, fn) {
  try { await fn() } catch (e) { check(name, false, e.message) }
}

await step('handshake', async () => {
  const init = await rpc('initialize', { protocolVersion: '2025-06-18', capabilities: {}, clientInfo: { name: 'e2e', version: '1' } })
  check('initialize', !!init.serverInfo, JSON.stringify(init))
  const list = await rpc('tools/list', {})
  check('tools/list has the tools', list.tools.length >= 20, `${list.tools.length} tools`)
})

let sdk = 0
await step('device_info', async () => {
  const info = await tool('device_info')
  sdk = Number((info.text.match(/API (\d+)/) || [])[1] || 0)
  check('device_info reports screen control on', /Screen control: on/.test(info.text), info.text)
  check('device_info reports notification reading on', /Notification reading: on/.test(info.text), info.text)
})
const canShoot = sdk >= 30

await step('home screen', async () => {
  await tool('key', { text: 'wake' })
  const home = await tool('key', { text: 'home' })
  check('key home works', !home.isError, home.text)
  const seen = await tool('screenshot', {}, 'home')
  check('screenshot lists elements', /^\[0\] /m.test(seen.text), seen.text.slice(0, 300))
  if (canShoot) check('screenshot returns a picture', !!seen.image && seen.image.data.length > 5000, seen.text.slice(-200))
})

await step('open an app and tap into it', async () => {
  const opened = await tool('open_app', { name: 'Settings', screenshot: canShoot }, 'settings')
  check('open_app Settings', !opened.isError && /app: com\.android\.settings/.test(opened.text), opened.text.slice(0, 300))
  const target = find(opened.text, /"(Network & internet|Network and internet|Apps|Battery|Display|Connected devices)[^"]*".* click/i)
    ?? find(opened.text, /"(Network & internet|Apps|Battery|Display)/i)
  check('found a settings row to tap', target !== null, opened.text.slice(0, 600))
  if (target === null) return
  const before = opened.text
  const tapped = await tool('tap', { element: target, screenshot: canShoot }, 'after-tap')
  check('tap by element changes the screen', !tapped.isError && tapped.text.split('\n').slice(2).join() !== before.split('\n').slice(2).join(), tapped.text.slice(0, 300))
  const back = await tool('key', { text: 'back' })
  check('key back returns', !back.isError && /com\.android\.settings/.test(back.text), back.text.slice(0, 200))
})

await step('scroll', async () => {
  const before = await tool('screenshot', { image: false })
  const after = await tool('scroll', { scroll_direction: 'down', scroll_amount: 6, screenshot: canShoot }, 'scrolled')
  check('scroll down moves the list', !after.isError && after.text.split('\n').slice(2).join() !== before.text.split('\n').slice(1).join(), after.text.slice(0, 200))
  await tool('scroll', { scroll_direction: 'up', scroll_amount: 10 })
})

await step('type into a field', async () => {
  let screen = await tool('screenshot', { image: false })
  let search = find(screen.text, /search/i)
  check('found the settings search box', search !== null, screen.text.slice(0, 600))
  if (search === null) return
  screen = await tool('tap', { element: search })
  const field = find(screen.text, / edit/)
  check('search opens an editable field', field !== null, screen.text.slice(0, 600))
  if (field === null) return
  const typed = await tool('type', { text: 'battery', element: field, screenshot: canShoot }, 'typed')
  check('typed text appears in the field', !typed.isError && /battery/i.test(typed.text), typed.text.slice(0, 500))
  const more = await tool('type', { text: ' saver' })
  check('typing appends to the focused field', /battery saver/i.test(more.text), more.text.slice(0, 400))
  const replaced = await tool('type', { text: 'wifi', replace: true })
  check('replace clears the field first', /"wifi"/i.test(replaced.text) && !/battery saver"/i.test(replaced.text.split('\n').find(l => / edit/.test(l)) || ''), replaced.text.slice(0, 400))
  const deleted = await tool('key', { text: 'delete' })
  check('key delete removes a character', /"wif"/i.test(deleted.text), deleted.text.slice(0, 400))
  await tool('key', { text: 'home' })
})

await step('coordinates, swipe and zoom', async () => {
  const seen = await tool('screenshot', { image: false })
  const size = seen.text.match(/Screen (\d+)x(\d+)/)
  check('screen size is reported', !!size, seen.text.slice(0, 100))
  if (!size) return
  const [w, h] = [Number(size[1]), Number(size[2])]
  const swiped = await tool('swipe', { start_coordinate: [Math.round(w / 2), Math.round(h * 0.7)], coordinate: [Math.round(w / 2), Math.round(h * 0.25)], screenshot: canShoot }, 'swiped-up')
  check('swipe is accepted', !swiped.isError, swiped.text.slice(0, 200))
  await tool('key', { text: 'home' })
  const tapped = await tool('tap', { coordinate: [Math.round(w / 2), Math.round(h / 2)] })
  check('tap by coordinate is accepted', !tapped.isError, tapped.text.slice(0, 200))
  const long = await tool('tap', { coordinate: [Math.round(w / 2), Math.round(h / 2)], long: true, screenshot: canShoot }, 'long-press')
  check('long press is accepted', !long.isError, long.text.slice(0, 200))
  await tool('key', { text: 'home' })
  if (canShoot) {
    const zoomed = await tool('zoom', { region: [0, 0, Math.round(w / 2), Math.round(h / 4)] }, 'zoom')
    check('zoom returns a picture', !!zoomed.image, zoomed.text)
  }
})

await step('system keys', async () => {
  const shade = await tool('key', { text: 'notifications', screenshot: canShoot }, 'shade')
  check('key notifications opens the shade', !shade.isError && /systemui/i.test(shade.text), shade.text.slice(0, 200))
  await tool('key', { text: 'back' })
  const recents = await tool('key', { text: 'recents' })
  check('key recents works', !recents.isError, recents.text.slice(0, 200))
  await tool('key', { text: 'home' })
})

await step('links and intents', async () => {
  const wifi = await tool('intent', { action: 'android.settings.WIFI_SETTINGS', screenshot: canShoot }, 'wifi-settings')
  check('intent opens a settings page', !wifi.isError && /com\.android\.settings/.test(wifi.text), wifi.text.slice(0, 300))
  const link = await tool('open_url', { url: 'tel:12345', screenshot: canShoot }, 'dialer')
  check('open_url tel: opens the dialer', !link.isError && /dialer|12345/i.test(link.text), link.text.slice(0, 300))
  await tool('key', { text: 'home' })
  const apps = await tool('list_apps')
  check('list_apps lists apps', /Settings \(com\.android\.settings\)/.test(apps.text), apps.text.slice(0, 300))
})

await step('notifications, clipboard, files, shell', async () => {
  const sent = await tool('notify', { title: 'From the test', text: 'code 482913' })
  check('notify is shown', /Shown/.test(sent.text), sent.text)
  await tool('wait', { duration: 1 })
  const copied = await tool('clipboard', { set: 'hello from e2e' })
  check('clipboard set', /Copied/.test(copied.text), copied.text)
  const shell = await tool('shell', { command: 'getprop ro.build.version.sdk' })
  check('shell runs', new RegExp(`exit 0\\s+${sdk}`).test(shell.text), shell.text)
  const wrote = await tool('file_write', { path: 'Download/familiar-e2e.txt', text: 'written by the test' })
  check('file_write', /Wrote \d+ bytes/.test(wrote.text), wrote.text)
  const read = await tool('file_read', { path: 'Download/familiar-e2e.txt' })
  check('file_read', read.text === 'written by the test', read.text)
  const listed = await tool('file_list', { path: 'Download' })
  check('file_list', /familiar-e2e\.txt/.test(listed.text), listed.text)
  const spoken = await tool('speak', { text: 'hello' })
  check('speak does not crash', true, spoken.text)
})

await step('errors are readable', async () => {
  const bad = await tool('tap', { element: 9999 })
  check('a stale element number gives a clear error', bad.isError && /latest screen reading/.test(bad.text), bad.text)
  const none = await tool('open_app', { name: 'zzz-no-such-app' })
  check('an unknown app gives a clear error', none.isError && /No installed app/.test(none.text), none.text)
})

await step('still alive at the end', async () => {
  const info = await tool('device_info')
  check('server still answers after everything', /Screen control: on/.test(info.text), info.text)
})

fs.writeFileSync(`${OUT}/transcript.txt`, transcript.join('\n'))
console.log(`\n${failures.length ? `${failures.length} FAILED: ${failures.join('; ')}` : 'ALL PASSED'}`)
process.exit(failures.length ? 1 : 0)
