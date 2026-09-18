// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Thibault Ducray
//
// This file is part of MyPwdTool's open-source sync/encryption core — see
// LICENSE-SYNC-CRYPTO.md at the repo root and https://mypwdtool.com/open-source/.
// The rest of this application is proprietary and NOT covered by this license.

package fr.tducray.mypwdtool.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Port of `Sync/SyncOutbox.swift`'s `SyncControlOutbox` — retry queue for one-shot group-control
 * messages (device_revoke, device_leave, key_rotate, device_hello, peer introductions), the same
 * ones `sendProtocolMessage`'s own doc comment here used to justify never retrying. That
 * assumption doesn't hold for revoke/leave/hello/peer introductions specifically: if the one send
 * attempt fails (most commonly, offline at that exact moment), the action is applied locally but
 * the rest of the group never learns about it until the user manually retries the same action —
 * no future poll or hello re-sends it on its own. Heartbeat is the one exception left un-retried,
 * per explicit direction — it's a pure liveness ping, superseded by the next one 30 minutes later
 * regardless.
 *
 * A genuine app-lifetime singleton (a Kotlin `object`, not a per-`SyncManager`-instance field
 * like the ordinary entry [SyncOutbox]) — and deliberately so. `SyncManager` here isn't a
 * persistent singleton the way its Swift counterpart (`SyncManager.shared`) is: a fresh instance
 * is constructed on every vault unlock and discarded on lock (see `MainActivity.kt`'s
 * `remember { SyncManager(...) } ... onDispose { syncManager.stopEngine() }`). If this queue were
 * a per-instance field instead, a `device_leave` retry queued right before the vault locks would
 * be garbage-collected along with the whole `SyncManager`+`SyncStore` object graph the moment
 * nothing else referenced it — not just "never drained," but silently destroyed. Making the queue
 * itself a permanent GC root keeps whatever a queued item's closure captures (typically
 * `this@SyncManager`, for `attemptDeviceRevokeSend`/`attemptResend`/etc.) alive for as long as the
 * item remains queued, with no need to redesign those closures to avoid capturing it.
 *
 * Drains itself on an internal timer (see [watcherScope]) rather than depending on any
 * `SyncManager` instance's own poll loop/engine lifecycle — the whole point is to keep retrying a
 * pending control message even after sync has been fully disabled on this device (`leaveGroup()`
 * stops the engine and clears `SyncStore` right after queuing a `device_leave` retry). Found live
 * 2026-09-18: an offline self-leave (disable sync) never reached the rest of the group even after
 * reconnecting, because nothing was left running to drain the queue — and on this platform,
 * specifically, the queue itself would have been garbage-collected too.
 *
 * In-memory only — doesn't survive a full process restart while still offline, matching the same
 * pre-existing, accepted limitation as [SyncOutbox].
 */
object SyncControlOutbox {
    /** [label] is for the retry-failure log line only. [send] returns `true` when delivered
     * (or moot — e.g. nothing left to send to). */
    data class Item(val label: String, val send: suspend () -> Boolean)

    private const val RETRY_INTERVAL_MS = 30_000L
    private const val SEND_DELAY_MS = 60L

    private val lock = Object()
    private val items = mutableListOf<Item>()
    private val watcherScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        watcherScope.launch {
            while (true) {
                delay(RETRY_INTERVAL_MS)
                drainOnce()
            }
        }
    }

    fun enqueue(item: Item) {
        synchronized(lock) { items.add(item) }
    }

    val isEmpty: Boolean get() = synchronized(lock) { items.isEmpty() }

    private suspend fun drainOnce() {
        val drained = synchronized(lock) {
            val result = items.toList()
            items.clear()
            result
        }
        for (item in drained) {
            val delivered = try {
                item.send()
            } catch (e: Exception) {
                println("[Sync] control message retry threw, will retry again later: ${item.label}: $e")
                false
            }
            if (!delivered) {
                println("[Sync] control message retry failed, will retry again later: ${item.label}")
                enqueue(item)
            }
            delay(SEND_DELAY_MS)
        }
    }
}
