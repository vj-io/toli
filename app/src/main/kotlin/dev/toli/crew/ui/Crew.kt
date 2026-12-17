package dev.toli.crew.ui

import android.content.ClipData
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PairScreen(pairing: PairingUi, scanner: @Composable (Modifier) -> Unit, actions: CrewActions, onClose: () -> Unit) = Column(Modifier.fillMaxSize()) {
    TopBar(onClose, stringResource(if (pairing == PairingUi.Scanning || pairing is PairingUi.Joining) R.string.join_title else R.string.add_phone))
    val pad = Modifier.padding(horizontal = Space.m).padding(top = Space.m)
    TwoPane(Modifier.weight(1f), start = {
        item {
            Column(pad.fillMaxWidth(), Arrangement.spacedBy(Space.m)) {
                when (pairing) {
                    PairingUi.Idle, PairingUi.Starting -> { QrFrame(null); Text(stringResource(R.string.pair_starting), style = Type.bodyText) }
                    is PairingUi.Showing -> QrFrame(pairing.qr)
                    PairingUi.Scanning -> Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(Shapes.panel).background(Ink.panel).border(1.dp, Ink.muted, Shapes.panel)) { scanner(Modifier.fillMaxSize()) }
                    is PairingUi.Joining -> Marked(Mark.WORKING) {
                        Head(stringResource(R.string.joining, pairing.host))
                        Text(pairing.step, style = Type.bodyText)
                    }
                    is PairingUi.Confirm -> {
                        Text(stringResource(R.string.confirm_with, pairing.name), style = Type.bodyText)
                        // Read out digit by digit, because the other person has to hear and compare it.
                        Text(pairing.code, Modifier.fillMaxWidth().semantics { contentDescription = pairing.code.toList().joinToString(" ") },
                            style = Type.dataBig.copy(fontSize = 76.sp, lineHeight = 88.sp), textAlign = TextAlign.Center, softWrap = false)
                        Head(stringResource(R.string.confirm_question))
                    }
                    is PairingUi.Failed -> {
                        Head(stringResource(R.string.pair_failed))
                        Text(pairing.why, style = Type.bodyText)
                    }
                }
            }
        }
    }, end = {
        item {
            Column(pad.fillMaxWidth(), Arrangement.spacedBy(Space.m)) {
                when (pairing) {
                    PairingUi.Idle, PairingUi.Starting -> ScanButton(actions)
                    is PairingUi.Showing -> {
                        Text(stringResource(R.string.pair_how), style = Type.bodyText)
                        pairing.joined.forEach { Marked(Mark.DONE) { Text(stringResource(R.string.joined, it), style = Type.strong) } }
                        if (pairing.joined.isNotEmpty()) WorkButton(stringResource(R.string.done), onClose, Modifier.fillMaxWidth())
                        CopyLink(pairing.qr)
                        HorizontalDivider(color = Ink.line)
                        Text(stringResource(R.string.join_other), style = Type.bodyText)
                        ScanButton(actions)
                    }
                    PairingUi.Scanning -> {
                        Text(stringResource(R.string.scan_how), style = Type.bodyText)
                        PasteLink(actions)
                    }
                    is PairingUi.Joining -> {}
                    is PairingUi.Confirm -> {
                        WorkButton(stringResource(R.string.yes_same), { actions.confirmPair(true) }, Modifier.fillMaxWidth())
                        LineButton(stringResource(R.string.no_different), { actions.confirmPair(false) }, Modifier.fillMaxWidth())
                    }
                    is PairingUi.Failed -> {
                        WorkButton(stringResource(R.string.show_new_code), actions::hostCrew, Modifier.fillMaxWidth())
                        ScanButton(actions)
                    }
                }
            }
        }
    })
}

@Composable
private fun ScanButton(actions: CrewActions) = LineButton(stringResource(R.string.scan_code), actions::scanToJoin, Modifier.fillMaxWidth(), R.drawable.ic_scan)

@Composable
private fun CopyLink(link: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    QuietButton(stringResource(R.string.copy_link), { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Toli", link))) } })
}

@Composable
private fun PasteLink(actions: CrewActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open) return QuietButton(stringResource(R.string.paste_link), { open = true })
    var link by rememberSaveable { mutableStateOf("") }
    Field(link, { link = it }, stringResource(R.string.link), keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
    WorkButton(stringResource(R.string.join), { actions.joinWith(link.trim()) }, Modifier.fillMaxWidth(), enabled = link.isNotBlank())
}

@Composable
private fun QrFrame(text: String?) = Box(Modifier.fillMaxWidth(), Alignment.Center) {
    Box(Modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1f).background(if (text == null) Ink.panel else Color.White, Shapes.panel)) { if (text != null) QrCode(text, Modifier.fillMaxSize()) }
}

/** Draws [text] as a QR code with its four-module quiet zone. Encoding runs off the main thread. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.qr_label)
    val code by produceState<BitMatrix?>(null, text) { value = withContext(Dispatchers.Default) { qr(text) } }
    Canvas(modifier.semantics { contentDescription = label }) {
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

@Composable
fun PhonesSheet(phones: List<PhoneUi>, onAdd: () -> Unit, onLeave: () -> Unit, onClose: () -> Unit) = Sheet(onClose) {
    Head(stringResource(R.string.phones_title))
    phones.forEach { p ->
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
            HorizontalDivider(Modifier.padding(bottom = 12.dp), color = Ink.line)
            Text(if (p.isSelf) stringResource(R.string.name_this_phone, p.name) else p.name, style = Type.strong)
            if (p.roles.isNotEmpty()) Text(p.roles.map { stringResource(roleWord(it)) }.joinToString(), style = Type.bodyText)
            if (p.doing.isNotEmpty()) Text(p.doing, style = Type.bodyText, color = Ink.work)
            if (!p.isSelf) Text(linkWords(p) + if (p.moves > 0) ". " + pluralStringResource(R.plurals.path_moves, p.moves, p.moves) else "", style = Type.small)
            p.status?.let { Text(powerWords(it), style = Type.small) }
        }
    }
    LineButton(stringResource(R.string.add_phone), onAdd, Modifier.fillMaxWidth(), R.drawable.ic_plus)
    if (phones.size > 1) LineButton(stringResource(R.string.leave_crew), onLeave, Modifier.fillMaxWidth())
}

@Composable
fun AskDialog(title: String, about: String, yes: String, no: String, onYes: () -> Unit, onNo: () -> Unit) = AlertDialog(
    onNo, { WorkButton(yes, onYes) }, dismissButton = { LineButton(no, onNo) }, containerColor = Ink.panel, shape = Shapes.panel,
    title = { Head(title) }, text = { Text(about, style = Type.bodyText) },
)
