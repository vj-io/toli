package dev.toli.crew.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The proof stores the PSS of Toli's whole process (the model is in it), so the card must say Toli's memory and not the app's. */
class MemoryLabelTest {
    private fun text(dir: String, name: String) = Regex("<string name=\"$name\">([^<]*)</string>").find(File("src/main/res/$dir/strings.xml").readText())!!.groupValues[1]
    private val driver = File("src/main/kotlin/dev/toli/crew/runtime/WebAppDriver.kt").readText()
    private val words = File("src/main/kotlin/dev/toli/crew/ui/Words.kt").readText()

    @Test fun theMemoryLabelNamesToliInBothLanguages() {
        assertEquals("Toli memory", text("values", "memory"))
        assertTrue(text("values-hi", "memory").contains("टोली"))
    }

    @Test fun theLabelStillShowsTheWholeProcessFigure() {
        assertTrue(driver.contains("appPssKb = withContext(Dispatchers.Default) { Debug.getPss() }"))
        assertTrue(words.contains("m.appPssKb?.let { add(stringResource(R.string.memory) to"))
    }
}
