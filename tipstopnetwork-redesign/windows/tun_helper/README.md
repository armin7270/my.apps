# TUN helper process — contract (Windows)

Contract + protocol skeleton. `main.cpp` in this directory implements
the JSON Lines protocol (start/status/stop, exit on stdin close) and
the runner side (`DirectEngine::StartTun`) spawns
`tipstopnetwork_tun_helper.exe` from next to the runner executable,
sends `start` with the Direct SOCKS, and preserves the helper's error
code. But Wintun adapter + packet forwarding are NOT vendored or
implemented in this repo yet, so `start` honestly answers
`NOT_IMPLEMENTED` and creates no adapter/routes/DNS (no black hole).
If the helper binary is absent, the runner itself answers
`NOT_IMPLEMENTED` naming the expected path and the same blocker.
See `docs/NATIVE-BRIDGE.md` for the full bridge contract.

Remaining to make TUN real: vendor Wintun (signed driver + wintun.dll,
with license/NOTICE), elevation check, adapter/address/MTU/DNS/routes
with engine-socket bypass, TUN<->SOCKS packet forwarding, and cleanup
restore in contract order.

## Why a helper process

- Creating a TUN adapter and changing routes/DNS needs elevation; the
  Flutter shell stays unelevated and only the helper is elevated.
- A core/helper crash must not take the shell down, and cleanup is a
  process-tree kill plus route/DNS restore.
- The same pattern hosts engine cores on Windows (Direct MASQUE/WARP,
  Xray, PoW, Tor, Geph) when they are wired.

## Transport

- The runner spawns the helper and talks over its **stdin/stdout**.
- **One JSON object per line** (JSON Lines), UTF-8, `\n`-terminated.
  No other output on stdout; logs go to stderr.
- Every request carries an `id`; every response echoes it. Unsolicited
  events carry `"event"` instead of `"id"`.
- The helper must exit when stdin closes (parent death = cleanup).

## Requests (runner → helper)

```json
{"id":1,"method":"start","params":{"engine":"direct","mtu":1500,"dns":["1.1.1.1","8.8.8.8"],"address":"10.10.10.2/32","routes":["0.0.0.0/0","::/0"],"socks":"127.0.0.1:10808"}}
{"id":2,"method":"status"}
{"id":3,"method":"stop"}
```

- `start` — create the TUN adapter, set address/MTU/DNS/routes, forward
  packets into the winning engine's local SOCKS (`socks`). Only ever
  sent after scan + start + real-traffic probe + exit proof passed.
  Starting when already started with identical params is a no-op
  success; different params require `stop` first (`ALREADY_RUNNING`).
- `status` — truthful state snapshot, never optimistic.
- `stop` — **idempotent**: remove routes, restore DNS, delete the
  adapter, exit forwarding. Stopping when never started is a no-op
  success. The runner may also kill the process tree as a last resort;
  the helper must still leave no routes/DNS behind on SIGTERM/close.

## Responses (helper → runner)

```json
{"id":1,"ok":true,"result":{"tunStarted":true,"adapter":"TipsTopNetwork"}}
{"id":2,"ok":true,"result":{"state":"running","engine":"direct","mtu":1500,"dns":["1.1.1.1","8.8.8.8"],"uptimeMs":12345}}
{"id":3,"ok":true,"result":{"stopped":true,"wasRunning":true}}
{"id":1,"ok":false,"error":{"code":"PERMISSION_DENIED","message":"elevation required to create TUN adapter"}}
```

- `state` ∈ `stopped | starting | running | stopping | failed`.
- Error `code` uses the same stable codes as the channel contract
  (`NOT_IMPLEMENTED`, `PERMISSION_DENIED`, `TUN_FAILED`, `TIMEOUT`,
  `CANCELLED`, `ALREADY_RUNNING`, `CLEANUP_FAILED`, `INTERNAL`).
- Until forwarding is wired, `start` must fail honestly with
  `NOT_IMPLEMENTED` and create **no** adapter/routes (no black hole).

## Events (helper → runner, unsolicited)

```json
{"event":"stateChanged","state":"failed","reason":"adapter removed by system"}
{"event":"log","level":"warn","message":"..."}
```

## Timeouts, cancellation, cleanup

- The runner applies the channel `timeoutMs` to `start`; on timeout it
  sends `stop`, waits briefly, then kills the process tree and reports
  `TIMEOUT` — never a late success.
- Cancellation (race loser / user cancel) is `stop` + kill fallback.
- Cleanup order on every exit path: routes → DNS restore → adapter
  removal → process exit. A cleanup failure is reported as
  `CLEANUP_FAILED` with the real reason, never swallowed silently.
- Engine upstream sockets must bypass the TUN (bind to the physical
  interface / exclude engine routes) so core traffic never loops.
