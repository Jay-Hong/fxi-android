package com.jay.fxi.service

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedFailureKind
import com.jay.fxi.data.remote.AuthenticatedHttpResponse
import com.jay.fxi.data.remote.dto.DeviceRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * [PushDeviceServer] over the protected API client, with no Android dependency so the production
 * mapping is judged on the JVM.
 *
 * A session holds one owner-bound snapshot, so its calls send without waiting for credentials
 * again. The transport still refuses a snapshot whose identity has moved on; that refusal is an
 * identity change, a cancellation, and never read as an answer — its status code included.
 */
internal class ApiPushDeviceServer(private val api: AuthenticatedApiClient) : PushDeviceServer {

    /**
     * Checks cancellation before it starts: the token provider fetches in its own scope, so a check
     * after the fetch began would not stop that fetch — only the call it would have served.
     */
    override suspend fun session(owner: AuthIdentityFence): PushServerSession? {
        currentCoroutineContext().ensureActive()
        return try {
            Session(api.captureSnapshot(owner))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private inner class Session(private val snapshot: AuthSnapshot) : PushServerSession {
        override suspend fun register(token: String): RegisterReply = try {
            val response = api.registerDevice(snapshot, DeviceRequest(deviceToken = token, platform = PLATFORM_ANDROID))
            val status = response.statusCode
            RegisterReply(
                when {
                    response.isSuccessful -> RegisterOutcome.REGISTERED
                    status == 403 -> RegisterOutcome.POST_REFUSED
                    status == 408 || status == 429 || status in 500..599 -> RegisterOutcome.POST_FAILED
                    else -> RegisterOutcome.POST_REJECTED
                },
                statedWaitSeconds(response.retryAfter)
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            RegisterReply(RegisterOutcome.POST_FAILED)
        }

        override suspend fun unregister(token: String): DeleteResult = try {
            deleteResultOf(api.unregisterDevice(snapshot, token))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DeleteResult.FAILED
        }
    }

    private companion object {
        const val PLATFORM_ANDROID = "android"
    }
}

/** The whole seconds a `Retry-After` states; zero when it states none. */
internal fun statedWaitSeconds(retryAfter: String?): Long = retryAfter?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: 0L

/**
 * A DELETE's answer. Only the endpoint's own "Device not found" says the row is absent for that
 * uid; any other 404 — an HTML page, an empty body, another meaning — keeps what is owed.
 */
internal fun deleteResultOf(response: AuthenticatedHttpResponse<Unit>): DeleteResult = when {
    response.isSuccessful -> DeleteResult.DELETED
    response.failure?.kind == AuthenticatedFailureKind.KNOWN_NOT_FOUND -> DeleteResult.ABSENT_FOR_UID
    else -> DeleteResult.FAILED
}
