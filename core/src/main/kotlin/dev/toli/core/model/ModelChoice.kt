package dev.toli.core.model

/** A model file that can run on the phone. [sha256] and [bytes] are checked after every download. */
data class ModelSpec(val id: String, val fileName: String, val url: String, val bytes: Long, val sha256: String)

object LocalModels {
    private const val BASE = "https://huggingface.co/litert-community/"
    val E2B = ModelSpec(
        "gemma-4-E2B", "gemma-4-E2B-it.litertlm", BASE + "gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        2_481_831_936, "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
    )
    val E4B = ModelSpec(
        "gemma-4-E4B", "gemma-4-E4B-it.litertlm", BASE + "gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
        3_486_040_064, "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
    )
}

/** Memory in kB as `/proc/meminfo` reports it. */
data class Mem(val totalKb: Long, val availKb: Long, val swapTotalKb: Long, val swapFreeKb: Long)

fun parseMeminfo(text: String): Mem {
    val m = text.lineSequence().mapNotNull { l ->
        val (k, v) = l.split(':', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
        k.trim() to (v.trim().substringBefore(' ').toLongOrNull() ?: return@mapNotNull null)
    }.toMap()
    return Mem(m["MemTotal"] ?: 0, m["MemAvailable"] ?: 0, m["SwapTotal"] ?: 0, m["SwapFree"] ?: 0)
}

private const val GIB_KB = 1024L * 1024
/** Policy, not measurements. Total memory a phone reports is lower than its box says (a box saying 8 GB read 7.06 GiB here). */
private const val MIN_TOTAL_GIB_KB = 4 * GIB_KB          // below this: no local model
private const val E4B_ALWAYS_GIB_KB = 19 * GIB_KB / 2    // 9.5 GiB and up: the bigger model without a trial
private const val E4B_TRIAL_GIB_KB = 13 * GIB_KB / 2     // 6.5 GiB and up with spare swap: the bigger model if a trial is fast enough
private const val E4B_TRIAL_SWAP_KB = 4 * GIB_KB
/** Policy: the larger model writes correct checks and the smaller one does not, so about 7 tokens a second (measured on the 8 GB test phone without speculative decoding) is accepted. */
const val MIN_E4B_DECODE_TPS = 5.0

/** [spec] null means no local model; [why] is plain words for the screen. [trialE4b] asks the caller to measure E4B and ask again. */
data class Pick(val spec: ModelSpec?, val why: String, val trialE4b: Boolean = false)

/** The one place that chooses the local model. [e4bDecodeTps] is the speed measured on this phone with E4B, or null if not measured. */
fun pickLocalModel(mem: Mem, e4bDecodeTps: Double? = null): Pick = when {
    mem.totalKb < MIN_TOTAL_GIB_KB -> Pick(null, "This phone has too little memory to run a model on it. Use a cloud model instead.")
    mem.totalKb >= E4B_ALWAYS_GIB_KB -> Pick(LocalModels.E4B, "This phone has enough memory for the larger model.")
    mem.totalKb >= E4B_TRIAL_GIB_KB && mem.swapFreeKb >= E4B_TRIAL_SWAP_KB -> when {
        e4bDecodeTps == null -> Pick(LocalModels.E2B, "Testing whether the larger model is fast enough here.", trialE4b = true)
        e4bDecodeTps >= MIN_E4B_DECODE_TPS -> Pick(LocalModels.E4B, "The larger model measured fast enough on this phone.")
        else -> Pick(LocalModels.E2B, "The larger model was too slow here, so the smaller one is used.")
    }
    else -> Pick(LocalModels.E2B, "This phone has enough memory for the smaller model.")
}

/** Null when loading may go ahead, otherwise a plain refusal. Swap counts, but a model that cannot fit in memory plus free swap would fail anyway. */
fun loadRefusal(mem: Mem, spec: ModelSpec): String? =
    if ((mem.availKb + mem.swapFreeKb) * 1024 < spec.bytes)
        "Not enough free memory to load the model. Close some apps and try again."
    else null
