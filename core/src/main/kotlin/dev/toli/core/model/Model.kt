package dev.toli.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable data class ModelMessage(val role: String, val text: String) // "user" or "assistant"

data class ModelRequest(
    val system: String,
    val messages: List<ModelMessage>,
    val temperature: Double = 0.2,
    val maxTokens: Int = 8_000,
    /** Ask for a single JSON value. Callers must still parse defensively. */
    val json: Boolean = false,
    /** Asked by another phone that borrows this phone's model. */
    val borrowed: Boolean = false,
)

sealed interface ModelDelta {
    data class Text(val text: String) : ModelDelta
    /** Last item of a successful stream. Costs are in US dollars when the endpoint reports them. */
    data class End(val inputTokens: Int? = null, val outputTokens: Int? = null, val costUsd: Double? = null, val cutOff: Boolean = false) : ModelDelta
}

class ModelError(message: String, val retryable: Boolean, cause: Throwable? = null) : Exception(message, cause)

/** Any model: on this phone, in the cloud, or borrowed from the Lead. Cancelling the flow stops the work. */
interface ModelClient {
    val name: String
    val local: Boolean
    fun stream(req: ModelRequest): Flow<ModelDelta>
    /** The model that answers [req]: [name], unless the client picks one of several per call. */
    fun nameFor(req: ModelRequest): String = name
}
