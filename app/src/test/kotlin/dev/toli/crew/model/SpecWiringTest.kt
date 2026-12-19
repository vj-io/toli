package dev.toli.crew.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * A text pin, not a behaviour test: [LocalModel] builds LiteRT configs, and LiteRT's classes cannot load in a JVM test. This reads
 * LocalModel.kt and fixes every code line that touches speculative decoding, the self-test's margin and the verdict file name, so
 * those go only through the functions the other JVM tests run ([SpecChoice], [gpuWins], [verdictName], [readVerdict]). A change to
 * any of these lines must update this list on purpose.
 */
class SpecWiringTest {
    private fun codeLines(touches: Regex) = File("src/main/kotlin/dev/toli/crew/model/LocalModel.kt").readLines().map { it.trim() }
        .filterNot { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") }
        .filter { touches.containsMatchIn(it) }

    @Test fun everySpeculativeDecodingSettingGoesThroughSpecChoice() {
        assertEquals(listOf(
            "@Volatile var specMode: SpeculativeDecodingMode? = SpeculativeDecodingMode.ON",
            "internal val specChoice = SpecChoice()",
            "var gpuSpec: Boolean by specChoice::onGpu",
            "val mode = specMode.takeIf { specChoice.forAnswers(onGpu) }",
            "enableSpeculativeDecoding = mode?.let { it != SpeculativeDecodingMode.OFF },",
            "speculativeDecodingConfig = mode?.let { SpeculativeDecodingConfig(it) },",
            "val e = Engine(config(useGpu, specChoice.forAnswers(useGpu)))",
            "maxNumTokens = CONTEXT_TOKENS, speculativeDecodingConfig = specMode.takeIf { spec }?.let { SpeculativeDecodingConfig(it) }, cacheDir = File(app.cacheDir, \"litert\").apply { mkdirs() }.path,",
            "Engine(config(gpu, specChoice.forCopyCheck(gpu))).use { e ->",
            "val e = Engine(config(gpu, specChoice.forVision(gpu)).copy(visionBackend = vision, maxNumImages = 1, speculativeDecodingConfig = null))",
        ), codeLines(Regex("""specMode|specChoice|SpecChoice\(|\bEngine\(|speculativeDecodingConfig|enableSpeculativeDecoding""")))
    }

    /** Kept-prefix copies with speculative decoding failed on the phone (LocalModelTest.e4bRepeatsTheProverCallsWithFixedTexts): off. */
    @Test fun keptPrefixCopiesAreOff() {
        assertEquals(listOf("@Volatile var warm = false"), codeLines(Regex("""var warm\b""")))
    }

    @Test fun theSelfTestDecidesWithGpuWinsAndTheVerdictUsesTheVersionedName() {
        assertEquals(listOf(
            "val gpuVerdict: Boolean? get() = readVerdict(File(app.filesDir, \"speed\"), spec.id, BuildConfig.VERSION_CODE)",
            "private val verdictFile get() = File(app.filesDir, \"speed/\" + verdictName(spec.id, BuildConfig.VERSION_CODE))",
            "fun settleVerdict() { if (!verdictFile.exists()) writeVerdict(\"untrusted\") }",
            "verdictFile.parentFile!!.mkdirs()",
            "val tmp = File(verdictFile.path + \".tmp\"); tmp.writeText(v); check(tmp.renameTo(verdictFile))",
            "use = gpuWins(callSeconds(cpu), callSeconds(gpu))",
            "Log.i(\"TOLI_MODEL\", \"selftest \${spec.id}: copy same, typical call cpu %.1f s, gpu %.1f s (gpuSpec=\$gpuSpec)\".format(callSeconds(cpu), callSeconds(gpu)))",
            "private fun callSeconds(s: LocalStats): Double = BENCH_TOKENS / (s.prefillTps ?: 1e-6) + TYPICAL_OUT / (s.decodeTps ?: 1e-6)",
            "private fun tpsFile(c: Context, spec: ModelSpec) = File(c.filesDir, \"speed/\${spec.id}-tps-\${BuildConfig.VERSION_CODE}\")",
            "internal fun gpuWins(cpuSeconds: Double, gpuSeconds: Double): Boolean = gpuSeconds <= GPU_MAX_SHARE * cpuSeconds",
            "internal fun verdictName(specId: String, versionCode: Int): String = \"\$specId-\$versionCode-t\$SELFTEST_VERSION\"",
            "internal fun readVerdict(dir: File, specId: String, versionCode: Int): Boolean? =",
            "File(dir, verdictName(specId, versionCode)).takeIf { it.exists() }?.let { runCatching { it.readText().trim() }.getOrNull() }?.let { it == \"gpu\" }",
        ), codeLines(Regex("""gpuWins|callSeconds|verdictName|readVerdict|verdictFile|VERSION_CODE""")))
    }
}
