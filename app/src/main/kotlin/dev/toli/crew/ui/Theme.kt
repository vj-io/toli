package dev.toli.crew.ui

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toli.crew.R

/** Toli's look: a working drawing. Every colour, size and face used by a screen comes from this file. */
object Ink {
    val ground = Color(0xFF0A2344)   // sheet
    val panel = Color(0xFF0F3B73)    // raised part
    val panelHigh = Color(0xFF174A8B)
    val line = Color(0x52E8F1FF)     // drawing lines, 32 %
    val lineFaint = Color(0x1FE8F1FF) // grid, 12 %
    val text = Color(0xFFE8F1FF)
    val muted = Color(0xFFA9C3E3)    // 7:1 on ground
    val work = Color(0xFFFFC857)     // the one action colour, and "in work"
    val onWork = Color(0xFF241A00)
    val pass = Color(0xFF8BE3B4)
    val fail = Color(0xFFFF9A8C)
}

object Space { val xs = 4.dp; val s = 8.dp; val m = 16.dp; val l = 24.dp; val xl = 40.dp; val touch = 48.dp }

object Shapes {
    val panel = RoundedCornerShape(6.dp)
    val tag = CutCornerShape(topEnd = 8.dp)
}

object Type {
    val head = FontFamily(Font(R.font.archivo_narrow_bold, FontWeight.Bold))
    val body = FontFamily(Font(R.font.mukta_regular, FontWeight.Normal), Font(R.font.mukta_semibold, FontWeight.SemiBold)) // Latin and Devanagari
    val mono = FontFamily(Font(R.font.plex_mono_regular, FontWeight.Normal), Font(R.font.plex_mono_medium, FontWeight.Medium))

    val display = TextStyle(fontFamily = head, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 36.sp, color = Ink.text)
    val title = TextStyle(fontFamily = head, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp, color = Ink.text)
    val bodyText = TextStyle(fontFamily = body, fontSize = 16.sp, lineHeight = 23.sp, color = Ink.text)
    val strong = bodyText.copy(fontWeight = FontWeight.SemiBold)
    val small = TextStyle(fontFamily = body, fontSize = 14.sp, lineHeight = 19.sp, color = Ink.muted)
    val data = TextStyle(fontFamily = mono, fontSize = 13.sp, lineHeight = 18.sp, color = Ink.muted)
    val dataBig = TextStyle(fontFamily = mono, fontWeight = FontWeight.Medium, fontSize = 20.sp, lineHeight = 24.sp, color = Ink.text)
}

@Composable
fun ToliTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Ink.work, onPrimary = Ink.onWork, background = Ink.ground, onBackground = Ink.text,
        surface = Ink.ground, onSurface = Ink.text, surfaceVariant = Ink.panel, onSurfaceVariant = Ink.muted,
        surfaceContainer = Ink.panel, surfaceContainerHigh = Ink.panelHigh, outline = Ink.line, error = Ink.fail,
    ),
    content = content,
)
