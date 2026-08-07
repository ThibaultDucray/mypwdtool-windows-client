// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Thibault Ducray
//
// This file is part of MyPwdTool's open-source sync/encryption core — see
// LICENSE-SYNC-CRYPTO.md at the repo root and https://tducray.fr/mypwdtool/open-source/.
// The rest of this application is proprietary and NOT covered by this license.

package fr.tducray.mypwdtool.relay

/** Port of `RelayError` in `Sync/RelayAPIClient.swift`. */
sealed class RelayError(message: String) : Exception(message) {
    data class RateLimited(val retryAfterSeconds: Int) :
        RelayError("Rate limited — retry after ${retryAfterSeconds}s")
    object Unauthorized : RelayError("Unauthorized — invalid token")
    object TokenExpired : RelayError("Token expired — please re-register")
    object ChallengeFailed : RelayError("Registration challenge failed")
    object NotFound : RelayError("Resource not found")
    data class ServerError(val statusCode: Int, val body: String) :
        RelayError("Server error $statusCode: $body")
    object InvalidResponse : RelayError("Invalid server response")
    data class NetworkError(override val cause: Throwable) : RelayError("Network error: ${cause.message}")
}
