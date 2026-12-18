package dev.toli.core.model

import dev.toli.core.agent.Prompts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** Two models behind one: [main] answers the calls [toMain] picks, [cheap] all others. [name] is the main model's; each call's own is [nameFor]. */
class TwoModels(private val cheap: ModelClient, private val main: ModelClient, private val toMain: (ModelRequest) -> Boolean) : ModelClient {
    override val name get() = main.name
    override val local get() = cheap.local && main.local
    override fun nameFor(req: ModelRequest) = pick(req).nameFor(req)
    override fun stream(req: ModelRequest): Flow<ModelDelta> = pick(req).stream(req)
    private fun pick(req: ModelRequest) = if (toMain(req)) main else cheap

    companion object {
        /** The cheap model writes the checks and the first version. The second opinion, changes, fixes and calls lent to other phones go to the main one. */
        fun forCrew(cheap: ModelClient, main: ModelClient) = TwoModels(cheap, main) { it.borrowed || (it.system != Prompts.CHECKS && it.system != Prompts.BUILD) }
    }
}

/**
 * [inner] for one piece of work: [name] is the model that answered its first call, whatever other work runs at the same time. Checks
 * name the model that wrote them, not the one that gave the second opinion on their numbers.
 */
class OneTask(private val inner: ModelClient) : ModelClient {
    @Volatile private var used: String? = null
    override val name get() = used ?: inner.name
    override val local get() = inner.local
    override fun nameFor(req: ModelRequest) = inner.nameFor(req)
    override fun stream(req: ModelRequest): Flow<ModelDelta> = flow { if (used == null) used = inner.nameFor(req); emitAll(inner.stream(req)) }
}
