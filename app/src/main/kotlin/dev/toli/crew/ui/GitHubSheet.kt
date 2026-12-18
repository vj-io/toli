package dev.toli.crew.ui

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.net.toUri
import dev.toli.crew.R
import kotlinx.coroutines.launch

private const val VERIFY = "https://github.com/login/device"

/** The open [job] on GitHub, if any. Signed out: a code or a pasted token. Waiting for the person: the code. Signed in: who, and Sign out. */
@Composable
fun GitHubSheet(github: GitHubUi, job: JobUi?, actions: CrewActions, onClose: () -> Unit) = Sheet(onClose) {
    Head(stringResource(R.string.github_title))
    job?.let { JobPart(it, github, actions) }
    when {
        github.login.isNotEmpty() -> {
            Say(stringResource(R.string.github_signed_in, github.login), Type.strong)
            if (github.problem.isNotEmpty()) { Badge(stringResource(R.string.problem), Face.PROBLEM); Say(github.problem, Type.strong) }
            Say(stringResource(R.string.github_kept))
            Say(stringResource(R.string.github_scope))
            Say(stringResource(R.string.github_revoke))
            DeskButton(stringResource(R.string.github_sign_out), actions::githubSignOut, Modifier.fillMaxWidth())
        }
        github.code.isNotEmpty() -> CodeView(github)
        else -> {
            Say(stringResource(R.string.github_about))
            Say(stringResource(R.string.github_scope))
            if (github.deviceFlow) DeskButton(stringResource(R.string.github_sign_in), actions::githubSignIn, Modifier.fillMaxWidth(), Look.MAIN)
            TokenForm(github, actions)
        }
    }
}

/** Where the job is linked, and why it is not mirrored; on a phone that is signed in also Unlink, or Link for an app with code. Other phones only read it. */
@Composable
private fun JobPart(job: JobUi, github: GitHubUi, actions: CrewActions) {
    val signedIn = github.login.isNotEmpty()
    if (job.repo.isNotEmpty()) {
        Say(stringResource(R.string.log_linked, job.repo), Type.strong)
        github.notes[job.id]?.let { Badge(stringResource(R.string.problem), Face.PROBLEM); Say(said(it), Type.strong) }
        if (signedIn) DeskButton(stringResource(R.string.github_unlink), actions::unlinkGitHub, Modifier.fillMaxWidth())
    } else if (signedIn && job.version != null) {
        Say(stringResource(R.string.github_link_about))
        if (github.waiting) Line(Face.WORK) { Say(stringResource(R.string.github_linking), Type.strong) }
        DeskButton(stringResource(R.string.github_link), actions::linkGitHub, Modifier.fillMaxWidth(), Look.MAIN, enabled = !github.waiting)
    }
}

@Composable
private fun CodeView(github: GitHubUi) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Say(stringResource(R.string.github_code_about))
    Head(github.code, style = Type.hero)
    DeskButton(stringResource(R.string.code_copy), { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Toli", github.code))) } }, Modifier.fillMaxWidth(), icon = R.drawable.ic_paste)
    DeskButton(stringResource(R.string.github_open), { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, VERIFY.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }, Modifier.fillMaxWidth(), Look.MAIN)
    if (github.waiting) Line(Face.WORK) { Say(stringResource(R.string.github_waiting), Type.strong) }
}

@Composable
private fun TokenForm(github: GitHubUi, actions: CrewActions) {
    var token by remember { mutableStateOf("") } // never in saved state, which Android may write to disk
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LabelledField(token, { token = it }, stringResource(R.string.github_paste), secret = true,
        keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), help = stringResource(R.string.github_token_safe)) {
        IcoButton(R.drawable.ic_paste, stringResource(R.string.github_paste_button), {
            scope.launch { clipboard.getClipEntry()?.clipData?.let { if (it.itemCount > 0) token = it.getItemAt(0).coerceToText(context).toString().trim() } }
        })
    }
    if (github.problem.isNotEmpty()) { Badge(stringResource(R.string.problem), Face.PROBLEM); Say(github.problem, Type.strong) }
    if (github.waiting) Line(Face.WORK) { Say(stringResource(R.string.github_checking), Type.strong) }
    DeskButton(stringResource(R.string.github_save), { actions.githubToken(token) }, Modifier.fillMaxWidth(), Look.MAIN, enabled = token.isNotBlank() && !github.waiting)
}
