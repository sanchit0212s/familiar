# Familiar

Familiar gives your AI agents an Android phone to use the way they already use your computer. It reads the screen, taps, types, swipes, opens apps and links, reads notifications and files, and runs shell commands. It does this through Android's accessibility service, the same mechanism screen readers use, and serves it all as an MCP server. Any MCP client can then use the phone: Claude on claude.ai, Claude Code on your computer, or a cloud session.

It works on Android 8 and later, and it needs no root and no USB cable.

```
  agent (claude.ai, Claude Code, cloud)
        │  MCP over HTTPS, with the phone's access key
        ▼
  relay (tiny Node server, ~150 lines, stores nothing)
        ▲  the phone long-polls outward: nothing on the phone is exposed
        │
  Familiar app on the phone ── accessibility service ── the screen
```

On the same Wi-Fi, Claude Code can also talk to the phone directly, with no relay.

## Set it up (about 10 minutes)

### 1. Install the app

Open the [latest release](../../releases/tag/familiar-latest) on the phone, download `familiar.apk`, open it and allow installing from that source when Android asks. Every push to `main` rebuilds it on GitHub Actions, after the tests pass.

### 2. Give it its abilities

Open Familiar. It walks you through each ability, and each step has a button that opens the right settings page:

| Ability | Why | Notes |
|---|---|---|
| See and touch the screen | The accessibility service. This is the core of the app. | **Android 13+:** sideloaded apps get "restricted setting". Go to App info > ⋮ > **Allow restricted settings**, then turn it on. |
| Take screenshots | Android 8-10 only. | Asked again after each reboot. Android 11+ needs nothing. |
| Read notifications | Lets agents read sign-in codes and messages without opening the shade. | |
| Files | Screenshots, photos, downloads, documents. | "All files access" on Android 11+. |
| Stay awake | Stops the battery saver from killing it. | On Xiaomi, Oppo, Vivo and Samsung, also set Familiar's battery mode to **No restrictions**, turn on **Autostart**, and lock it in Recents. These phones switch accessibility services off otherwise. |

### 3. Put up your own relay

The relay passes messages between Claude and the phone. The phone only ever connects outward, so nothing on it is exposed. Each person runs their own, which takes one click:

- **Vercel:** [![Deploy with Vercel](https://vercel.com/button)](https://vercel.com/new/clone?repository-url=https%3A%2F%2Fgithub.com%2Fsanchit0212s%2Ffamiliar&root-directory=relay-vercel&project-name=familiar-relay) uses `relay-vercel/`, which runs on Vercel Functions, Queues and the Runtime Cache. An idle phone checks in every few seconds instead of holding a connection open, so one phone stays within the free plan.
- **Render (free):** in the Render dashboard, choose **New > Blueprint** and pick your fork. `render.yaml` deploys `relay/`.
- **Anywhere else:** run `node relay/server.mjs` (Node 18+, no dependencies) behind HTTPS.

Optionally set `FAMILIAR_TOKENS=<your key>` on the relay so it serves only your phone. Paste the relay address into Familiar (Connection > Advanced). The status should change to **online and ready**.

If you build the APK in your own fork, set the repository variable `FAMILIAR_RELAY` to your relay's address and it will be built into the app.

### 4. Connect Claude

Familiar shows the phone's link, ready to copy.

- **claude.ai** (chat, the Claude apps and cloud sessions): go to Settings > Connectors > **Add custom connector**, name it "My phone" and paste the link.
- **Claude Code:** `claude mcp add --transport http phone https://<relay>/mcp --header "Authorization: Bearer <key>"`
- **Claude Code on the same Wi-Fi, without a relay:** `claude mcp add --transport http phone http://<phone-ip>:8765/mcp --header "Authorization: Bearer <key>"`

Now ask Claude: *"On my phone, open Settings and tell me how much storage is free."*

## What the agent can do

| Tool | What it does |
|---|---|
| `screenshot` | Returns a numbered list of everything on screen (text, role, position, state) plus a picture. |
| `tap` | Taps by element number or by `[x, y]`. Supports `long` press and double tap. |
| `type` | Enters text into a field, with optional `replace` and `submit` (presses enter/search/send). |
| `scroll` / `swipe` | Scrolls the screen or one element; swipes or drags between two points. |
| `key` | back, home, recents, notifications, quick_settings, enter, delete, wake, lock, volume, take_screenshot |
| `zoom` | Returns a full-resolution crop for small text. |
| `wait` | Waits for something slow, then reads the screen again. |
| `open_app` / `list_apps` | Opens an app by name or package. |
| `open_url` / `intent` | Opens web links and deep links (`tel:`, `upi:`, `geo:`…) or any activity, such as a specific settings page. |
| `notifications` | Reads current notifications, including codes and messages. |
| `clipboard` | Reads or sets the clipboard. |
| `file_list` / `file_read` / `file_write` / `download` | Works with shared storage; images come back as pictures. |
| `shell` | Runs `sh -c` as the app's user: `getprop`, `ls`, `ping`, `pm`… |
| `notify` / `speak` | Sends you a notification, or says something aloud. |
| `device_info` | Model, Android version, battery, lock state, and which abilities are on. |

The design copies what makes desktop computer-use agents reliable:

- **Element numbers first:** the agent taps `[12]` instead of guessing pixels, and coordinates remain for games, maps and canvases.
- **Fresh state after every action:** each action waits for the screen to stop changing, then returns the new element list, so the agent never acts on a stale screen. A picture is added only when asked for, which keeps the loop fast and cheap.
- **Claude's own computer-use vocabulary:** `coordinate`, `start_coordinate`, `scroll_direction`, `scroll_amount`, `key {text}` and `wait {duration}`.
- **Layered typing:** it tries Android 13's keyboard channel first, then setting the field's text, then pasting. That covers WebViews and custom fields where one method fails.

## Limits worth knowing

- **Lock screen:** if the phone has a PIN, an agent can wake it but not unlock it. On a phone dedicated to Claude, use no PIN, or Smart Lock (trusted place or device).
- **Apps that block screenshots** (banking, some video apps) show black in the picture. Their element list still works.
- **Android forbids accessibility services from** granting permissions in system dialogs on some versions, unlocking the SIM, and touching a few secure system screens. Expect an occasional "please tap Allow" moment.
- **Android 8-10:** screenshots need consent again after each reboot.
- **The access key controls the phone.** Anyone holding it, or the connector URL, can operate the phone. Use **Make a new key** if it leaks. Set `FAMILIAR_TOKENS` on your relay.
- **Use a phone you are comfortable handing over.** Claude sees whatever is on the screen. A spare phone without banking apps is ideal.

## Layout

```
  core/      the MCP server, tool definitions, HTTP server, relay client (plain Kotlin, tested on the JVM)
  app/       the Android app: accessibility driver, capture, setup screen
  relay/     the relay (Node, no dependencies)
  appcheck/  type-checks app/ against the Android framework without the Android SDK (FAMILIAR_LOCAL_CHECK=1)
  relay-vercel/  the relay for Vercel
  e2e/       the end-to-end test that drives real emulators through MCP
```

To build locally: run `./gradlew :app:assembleDebug` with the Android SDK installed. To run the tests: `FAMILIAR_LOCAL_CHECK=1 ./gradlew :core:test`. Add `FAMILIAR_RELAY_URL=http://127.0.0.1:8787` while `node relay/server.mjs` runs to include the relay round-trip.

## License

MIT. See [LICENSE](LICENSE).
