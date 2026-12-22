package com.doorking.gate.core.network

import kotlin.coroutines.cancellation.CancellationException

sealed interface PortalBuzzResult {
    data class Opened(val alreadyOpen: Boolean, val cooldownSeconds: Int) : PortalBuzzResult
    data object RequiresStepUp : PortalBuzzResult
    data class Busy(val message: String) : PortalBuzzResult
    data class Failed(val message: String) : PortalBuzzResult
}

class PortalBuzzClient(private val api: DoorkingApi) {
    suspend fun buzz(
        phone: String,
        relay: Int,
        code: String? = null,
        interactiveStepUp: Boolean = false,
    ): PortalBuzzResult = try {
        val response = api.portalBuzz(
            phone,
            BuzzRequest(relay, code),
            noInteractiveStepUp = if (interactiveStepUp) null else "1",
        )
        val result = response.body()
        if (response.isSuccessful) {
            if (result?.ok == true) {
                PortalBuzzResult.Opened(result.alreadyOpen, result.cooldownSeconds)
            } else {
                PortalBuzzResult.Failed("The server did not confirm the gate opened.")
            }
        } else {
            val status = response.code()
            val error = ApiClientFactory.parseApiErrorResponse(response.errorBody()?.use { it.string() })
            val message = ApiClientFactory.formatApiError(error, status, "Unable to open the gate")
            when {
                status == 403 && error?.stepUp == true -> PortalBuzzResult.RequiresStepUp
                status == 409 || status == 429 || status == 503 -> PortalBuzzResult.Busy(message)
                else -> PortalBuzzResult.Failed(message)
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        PortalBuzzResult.Failed(ApiClientFactory.parseErrorMessage(error))
    }
}
