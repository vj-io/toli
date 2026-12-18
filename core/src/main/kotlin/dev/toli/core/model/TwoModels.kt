package dev.toli.core.model

import kotlinx.coroutines.flow.Flow

/**
 * Two models behind one: [main] answers the calls [toMain] picks, [cheap] all others. [name] is the model of the newest call, so a
 * version in the log names the model that wrote it.
 */
class TwoModels(private val cheap: ModelClient, private val main: ModelClient, private val toMain: (ModelRequest) -> Boolean) : ModelClient {
    // ponytail: the newest call, not the caller's call; a call for other work starting in between can lend its name. Fine while one job runs at a time.
    @Volatile private var last = cheap
    override val name get() = last.name
    override val local get() = cheap.local && main.local
    override fun stream(req: ModelRequest): Flow<ModelDelta> = (if (toMain(req)) main else cheap).also { last = it }.stream(req)
}
