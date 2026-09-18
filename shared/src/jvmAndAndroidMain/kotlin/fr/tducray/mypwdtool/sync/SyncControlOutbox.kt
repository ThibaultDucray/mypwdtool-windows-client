// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Thibault Ducray
//
// This file is part of MyPwdTool's open-source sync/encryption core — see
// LICENSE-SYNC-CRYPTO.md at the repo root and https://mypwdtool.com/open-source/.
// The rest of this application is proprietary and NOT covered by this license.

package fr.tducray.mypwdtool.sync

/**
 * Port of `Sync/SyncOutbox.swift`'s `SyncControlOutbox` — retry queue for one-shot group-control
 * messages (device_revoke, device_leave, key_rotate, device_hello, peer introductions), the same
 * ones `sendProtocolMessage`'s own doc comment here used to justify never retrying: "Protocol
 * messages (hello/heartbeat/leave) aren't retried through the outbox... a future poll/hello will
 * re-sync anything that matters." That assumption doesn't hold for revoke/leave/hello/peer
 * introductions specifically: if the one send attempt fails (most commonly, offline at that exact
 * moment), the action is applied locally but the rest of the group never learns about it until
 * the user manually retries the same action — no future poll or hello re-sends it on its own.
 * Found live 2026-09-18. Heartbeat is the one exception left un-retried, per explicit direction —
 * it's a pure liveness ping, superseded by the next one 30 minutes later regardless.
 *
 * Each [Item]'s `send` re-derives its own payload from current [SyncStore] state on every attempt
 * (see `SyncManager.attemptDeviceRevokeSend`/`attemptKeyRotationSend`/`attemptProtocolMessage`)
 * rather than replaying a frozen snapshot — recipients and the current SGK may have changed
 * between the first attempt and a retry (e.g. a second revoke happened while still offline). The
 * one exception is `device_leave` (and the key rotation paired with it), whose closures capture
 * an already-built, frozen [fr.tducray.mypwdtool.relay.OutboundRelayMessage] instead —
 * `leaveGroup()` clears the local `SyncStore` right after attempting the send, so by retry time
 * there is no "current state" left to re-derive from.
 *
 * Drained alongside [SyncOutbox] by `sendOutboxItems()`, riding the exact same retry cadence
 * (poll loop's safety net, `kickDrain`, engine start) with no separate scheduling needed.
 * In-memory only, like [SyncOutbox] — doesn't survive a full process restart while still offline,
 * matching that same pre-existing, accepted limitation.
 */
class SyncControlOutbox {
    /** [label] is for the retry-failure log line only. [send] returns `true` when delivered
     * (or moot — e.g. nothing left to send to). */
    data class Item(val label: String, val send: suspend () -> Boolean)

    private val lock = Object()
    private val items = mutableListOf<Item>()

    fun enqueue(item: Item) {
        synchronized(lock) { items.add(item) }
    }

    fun drain(): List<Item> = synchronized(lock) {
        val drained = items.toList()
        items.clear()
        drained
    }

    val isEmpty: Boolean get() = synchronized(lock) { items.isEmpty() }
}
