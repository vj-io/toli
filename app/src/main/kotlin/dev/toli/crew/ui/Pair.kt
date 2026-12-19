package dev.toli.crew.ui

import android.content.ClipData
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import dev.toli.crew.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the screen shows: the state of the pairing, or what came of it, because the state goes back to Idle when a phone has linked. */
private enum class Show { STATE, LINKED, LINKING, ASK }

/**
 * Adding a phone, or joining one. [linked] are the phones that came while this screen was open. [linking] has compared its
 * digits and is on its way. [joiner] is true on the phone that joins.
 */
@Composable
fun PairScreen(
    pairing: PairingUi, linked: List<String>, linking: String?, joiner: Boolean, scanner: @Composable (Modifier) -> Unit, actions: CrewActions,
    onYes: (String) -> Unit, onAgain: () -> Unit, onClose: () -> Unit,
) = Column(Modifier.fillMaxSize()) {
    TopRow(onClose, label = stringResource(R.string.back), title = stringResource(if (pairing == PairingUi.Scanning || joiner) R.string.join_title else R.string.add_phone))
    val busy = pairing == PairingUi.Scanning || pairing is PairingUi.Joining || pairing is PairingUi.Confirm || pairing is PairingUi.Failed
    val now = still()
    val late by produceState(now) { delay(400); value = true } // a code that was just asked for arrives first, so the question does not flash up
    val show = when {
        busy -> Show.STATE
        linked.isNotEmpty() -> Show.LINKED
        linking != null -> Show.LINKING
        pairing == PairingUi.Idle && late -> Show.ASK
        else -> Show.STATE
    }
    val side = Modifier.padding(horizontal = Space.l)
    val wide = Modifier.fillMaxWidth()
    BoxWithConstraints(Modifier.weight(1f)) {
        // The other phone has to see all of the code without scrolling, also when this one lies on its side.
        val bar = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
        val seen = Modifier.widthIn(max = (maxHeight - bar - Space.m).coerceIn(200.dp, 380.dp)).fillMaxWidth().aspectRatio(1f)
        TwoPane(gap = Space.l, last = true, start = {
            when (show) {
                Show.LINKED -> Tile(side.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, Face.FIXED, PaddingValues(Space.l)) {
                    Badge(stringResource(R.string.linked), Face.FIXED)
                    linked.forEach { Head(stringResource(if (joiner) R.string.linked_with else R.string.joined, it)) }
                }
                Show.LINKING -> Tile(side.fillMaxWidth(), Face.WORK) { Say(stringResource(if (joiner) R.string.joining else R.string.is_joining, linking.orEmpty()), Type.strong) }
                Show.ASK -> Say(stringResource(R.string.pair_ask), Type.strong, side)
                Show.STATE -> {}
            }
            if (show == Show.STATE) when (pairing) {
                PairingUi.Idle -> {}
                PairingUi.Starting -> Tile(side.fillMaxWidth(), Face.WORK) { Say(stringResource(R.string.pair_starting), Type.strong) }
                is PairingUi.Showing -> Box(side.fillMaxWidth(), Alignment.Center) { QrCode(pairing.qr, seen) }
                PairingUi.Scanning -> Box(side.fillMaxWidth(), Alignment.Center) { Box(seen.clip(Shapes.tile).background(Ink.ink).border(Edge.line, Ink.ink, Shapes.tile)) { scanner(Modifier.fillMaxSize()) } }
                is PairingUi.Joining -> {
                    pairing.code?.let { Digits(it, side) }
                    Tile(side.fillMaxWidth(), Face.WORK) { Head(stringResource(R.string.joining, pairing.host)); Say(pairing.step) }
                }
                is PairingUi.Confirm -> {
                    Say(stringResource(R.string.confirm_with, pairing.name), modifier = side)
                    Digits(pairing.code, side)
                    Head(stringResource(R.string.confirm_question), side)
                }
                is PairingUi.Failed -> Tile(side.fillMaxWidth()) {
                    Badge(stringResource(R.string.problem), Face.PROBLEM)
                    Head(stringResource(R.string.pair_failed))
                    Say(said(pairing.why))
                }
            }
        }, end = {
            Column(side, Arrangement.spacedBy(Space.m)) {
                when (show) {
                    Show.LINKED -> {
                        DeskButton(stringResource(R.string.done), onClose, wide, Look.MAIN)
                        DeskButton(stringResource(R.string.add_another), onAgain, wide, icon = R.drawable.ic_plus)
                    }
                    Show.ASK -> { DeskButton(stringResource(R.string.show_new_code), onAgain, wide, Look.MAIN); ScanButton(actions) }
                    Show.LINKING, Show.STATE -> {}
                }
                if (show == Show.STATE) when (pairing) {
                    PairingUi.Idle -> {}
                    PairingUi.Starting -> ScanButton(actions)
                    is PairingUi.Showing -> {
                        Say(stringResource(R.string.pair_how), Type.strong)
                        pairing.joined.forEach { Line(Face.DONE) { Say(stringResource(R.string.joined, it), Type.strong) } }
                        if (pairing.joined.isNotEmpty()) DeskButton(stringResource(R.string.done), onClose, wide, Look.MAIN)
                        CopyLink(pairing.qr)
                        Say(stringResource(R.string.join_other), modifier = Modifier.padding(top = Space.m))
                        ScanButton(actions)
                    }
                    PairingUi.Scanning -> { Say(stringResource(R.string.scan_how), Type.strong); PasteLink(actions) }
                    is PairingUi.Joining -> {}
                    is PairingUi.Confirm -> {
                        DeskButton(stringResource(R.string.yes_same), { onYes(pairing.name); actions.confirmPair(true) }, wide, Look.MAIN)
                        DeskButton(stringResource(R.string.no_different), { actions.confirmPair(false) }, wide)
                    }
                    is PairingUi.Failed -> { DeskButton(stringResource(R.string.show_new_code), onAgain, wide, Look.MAIN); ScanButton(actions) }
                }
            }
        })
    }
}

/** Read out digit by digit, because the other person has to hear and compare them. */
@Composable
private fun Digits(code: String, modifier: Modifier) = Row(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = code.toList().joinToString(" ") }, Arrangement.spacedBy(Space.s)) {
    code.forEach { Tile(Modifier.weight(1f)) { Say("$it", Type.number.copy(fontSize = 60.sp, lineHeight = 64.sp), Modifier.fillMaxWidth(), maxLines = 1, align = TextAlign.Center) } }
}

@Composable
private fun ScanButton(actions: CrewActions) = DeskButton(stringResource(R.string.scan_code), actions::scanToJoin, Modifier.fillMaxWidth(), icon = R.drawable.ic_scan)

@Composable
private fun CopyLink(link: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    DeskButton(stringResource(R.string.copy_link), { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Toli", link))) } }, Modifier.fillMaxWidth())
}

@Composable
private fun PasteLink(actions: CrewActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open) return DeskButton(stringResource(R.string.paste_link), { open = true }, Modifier.fillMaxWidth(), icon = R.drawable.ic_paste)
    var link by rememberSaveable { mutableStateOf("") }
    LabelledField(link, { link = it }, stringResource(R.string.link), keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
    DeskButton(stringResource(R.string.join), { actions.joinWith(link.trim()) }, Modifier.fillMaxWidth(), Look.MAIN, enabled = link.isNotBlank())
}

/** Draws [text] as a QR code with its four-module quiet zone. Encoding runs off the main thread. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier, label: String = stringResource(R.string.qr_label)) {
    val code by produceState<BitMatrix?>(null, text) { value = withContext(Dispatchers.Default) { qr(text) } }
    Canvas(modifier.background(Color.White, Shapes.tile).border(Edge.line, Ink.ink, Shapes.tile).semantics { contentDescription = label }) {
        val m = code ?: return@Canvas
        val cell = (size.minDimension / m.width).toInt().toFloat() // whole pixels keep the edges sharp for a camera
        val off = ((size.minDimension - cell * m.width) / 2).toInt().toFloat()
        for (y in 0 until m.height) {
            var x = 0
            while (x < m.width) {
                if (!m[x, y]) { x++; continue }
                val from = x
                while (x < m.width && m[x, y]) x++
                drawRect(Color.Black, Offset(off + from * cell, off + y * cell), Size((x - from) * cell, cell))
            }
        }
    }
}

fun qr(text: String): BitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
