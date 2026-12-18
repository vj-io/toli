package dev.toli.crew.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An example app has no screenshots: where one is missing there is no empty outline and no gap. */
class ShotTest : OnScreen() {
    private fun heights(shot: suspend (String) -> ImageBitmap?): Pair<Float, Float> {
        open("list")
        draw { Column(Modifier.testTag("col")) { Shot("h", "picture", shot, Modifier.width(100.dp).height(150.dp)); Text("after", Modifier.testTag("text")) } }
        rule.waitForIdle()
        fun tall(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot().let { it.bottom.value - it.top.value }
        return tall("col") to tall("text")
    }

    @Test fun missingPictureTakesNoRoom() {
        val (column, text) = heights { null }
        assertEquals(text, column, 0.5f)
    }

    @Test fun foundPictureTakesItsRoom() {
        val (column, text) = heights { ImageBitmap(100, 100) }
        assertTrue("the picture is drawn", column > text + 50)
    }
}
