@file:OptIn(ExperimentalTextApi::class)

package dev.toli.crew.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.toli.crew.R

/**
 * Toli's look, "Ops Desk": one board of white tiles on paper, thick ink borders, lime for fixed, coral for a problem.
 * Every colour, size, face and duration used by a screen comes from this file.
 * Lime and coral are fills only. Text on them is always ink: white on coral is 3.2:1 and lime on paper is unreadable.
 */
object Ink {
    val paper = Color(0xFFF0EDE8)     // desk
    val grid = Color(0x120A0A0A)      // faint 60 px squares behind the board
    val tile = Color(0xFFFFFEFB)
    val ink = Color(0xFF0A0A0A)       // borders, text, and the fill of whatever is working right now
    val muted = Color(0xFF65615A)     // labels, 6:1 on tile
    val onInk = Color(0xFFF0EDE8)
    val onInkMuted = Color(0xFFB9B5AD)
    val fixed = Color(0xFFC8FF00)     // proved, and the one main button on a screen
    val problem = Color(0xFFFF4D3D)   // failed or blocked
    val shade = Color(0x2E0A0A0A)     // soft drop under a tile
}

object Space { val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 24.dp; val xxl = 40.dp; val touch = 48.dp }

object Edge { val line = 2.dp; val heavy = 3.dp; val hard = 4.dp /* offset of the solid shadow under buttons, buttons only */; val grid = 24.dp }

object Shapes {
    val tile = RoundedCornerShape(18.dp)
    val button = RoundedCornerShape(12.dp)
    val card = RoundedCornerShape(10.dp)
    val chip = RoundedCornerShape(8.dp)
    val pill = RoundedCornerShape(percent = 50)
    val pip = RoundedCornerShape(5.dp)
}

/** Milliseconds. With animations turned off in Android settings, every change is a cut. */
object Motion { const val press = 90; const val flip = 260; const val open = 320; const val ring = 520; const val stagger = 45 }

object Type {
    private fun archivo(w: Int) = Font(R.font.archivo, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    private fun mono(w: Int) = Font(R.font.jetbrains_mono, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

    // Devanagari is not in these files. Android draws it with its own Hindi face at the same weight.
    val archivo = FontFamily(archivo(400), archivo(600), archivo(900))
    val mono = FontFamily(mono(400), mono(700))

    val hero = TextStyle(fontFamily = archivo, fontWeight = FontWeight.Black, fontSize = 38.sp, lineHeight = 40.sp, letterSpacing = (-0.02).em, color = Ink.ink)
    val title = TextStyle(fontFamily = archivo, fontWeight = FontWeight.Black, fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = (-0.01).em, color = Ink.ink)
    val number = TextStyle(fontFamily = archivo, fontWeight = FontWeight.Black, fontSize = 34.sp, lineHeight = 36.sp, color = Ink.ink, fontFeatureSettings = "tnum")
    val button = TextStyle(fontFamily = archivo, fontWeight = FontWeight.Black, fontSize = 17.sp, lineHeight = 20.sp, color = Ink.ink)
    val body = TextStyle(fontFamily = archivo, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp, color = Ink.ink)
    val strong = body.copy(fontWeight = FontWeight.SemiBold)
    val small = body.copy(fontSize = 14.sp, lineHeight = 19.sp, color = Ink.muted)
    val label = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.04.em, color = Ink.muted)
    val code = TextStyle(fontFamily = mono, fontSize = 12.sp, lineHeight = 17.sp, color = Ink.onInk)
}

@Composable
fun ToliTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = Ink.ink, onPrimary = Ink.onInk, secondary = Ink.fixed, onSecondary = Ink.ink,
        background = Ink.paper, onBackground = Ink.ink, surface = Ink.tile, onSurface = Ink.ink,
        surfaceVariant = Ink.paper, onSurfaceVariant = Ink.muted, surfaceContainer = Ink.tile, surfaceContainerHigh = Ink.tile,
        surfaceContainerLow = Ink.tile, surfaceContainerHighest = Ink.paper, outline = Ink.ink, outlineVariant = Ink.muted,
        error = Ink.problem, onError = Ink.ink,
    ),
    content = content,
)
