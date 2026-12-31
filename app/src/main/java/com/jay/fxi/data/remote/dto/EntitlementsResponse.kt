package com.jay.fxi.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/**
 * `GET /api/entitlements` wire body.
 *
 * Mirrors `app/schemas.py::EntitlementsResponse` exactly:
 *  - `krx_visible` is required and is the single KRX signal (G3 ∧ G2 ∧ G1 ∧ premium). The client
 *    does not recompute the gate combination.
 *  - `premium_pending=true` arrives with HTTP 200, not 503, and carries a fail-closed
 *    `krx_visible=false` plus a suggested `retry_after_seconds`.
 *
 * `krx_visible` and `premium_active` deliberately have no Kotlin default: WireJson forbids defaults on
 * required fields, so an envelope missing either is a decode error rather than a silent `false`.
 * One that says inactive without saying whether that is decided is a decode error too: nothing in it is applied.
 */
@Serializable
data class EntitlementsResponse(
    @SerialName("krx_visible") val krxVisible: Boolean,
    @SerialName("premium_active") val premiumActive: Boolean,
    @SerialName("premium_pending") val premiumPending: Boolean =
        if (premiumActive) false else throw SerializationException("premium_active=false without premium_pending"),
    @SerialName("retry_after_seconds") val retryAfterSeconds: Int? = null
)
