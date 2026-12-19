package dev.toli.crew.ui

import android.content.res.Resources
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.toli.core.NodeId
import dev.toli.core.crew.Doing
import dev.toli.core.crew.Factor
import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.Role
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Metrics
import dev.toli.core.job.Step
import dev.toli.core.link.PathKind
import dev.toli.core.translated
import dev.toli.crew.R

/** What the engine, a model or another phone said, in the language of this phone. What Toli does not know stays as it came. */
fun Resources.said(text: String): String = translated(text, getStringArray(R.array.said).asList())

@Composable
fun said(text: String): String = LocalResources.current.let { here -> remember(text, here) { here.said(text) } }

/** The model names the checks. One that it gave no name is called "Check 3", and only that is Toli's own word. */
@Composable
fun checkTitle(title: String): String = Regex("Check (\\d+)").matchEntire(title)?.let { stringResource(R.string.check_number, it.groupValues[1]) } ?: title

// State turned into sentences. Everything a user reads comes from strings.xml, except text a model or another phone wrote.

@Composable
fun doing(phone: PhoneUi, phase: Phase?, working: Boolean, crew: Int): String = stringResource(
    when {
        phone.away -> R.string.doing_away
        working -> told(phone)?.let(::toldWord) ?: when (phase) {
            Phase.CHECKS -> R.string.doing_checks
            Phase.PLAN -> R.string.doing_plan
            Phase.PROVE -> R.string.doing_prove
            Phase.FIX -> R.string.doing_fix
            else -> R.string.doing_code
        }
        told(phone) == Doing.SHOW -> R.string.doing_show
        phase != null && !phase.ended -> R.string.doing_wait
        crew == 1 -> R.string.doing_all
        else -> phone.roles.firstOrNull()?.let(::roleWord) ?: R.string.doing_ready
    }
)

@StringRes
fun toldWord(d: Doing) = when (d) {
    Doing.READY -> R.string.doing_ready
    Doing.CHECKS -> R.string.doing_checks
    Doing.CODE -> R.string.doing_code
    Doing.SHOW -> R.string.doing_show
    Doing.TEST -> R.string.doing_prove
    Doing.FIX -> R.string.doing_fix
    Doing.WAIT -> R.string.doing_wait
    Doing.AWAY -> R.string.doing_away
}

@StringRes
fun roleWord(role: Role) = when (role) {
    Role.LEAD -> R.string.role_lead
    Role.STAGE -> R.string.role_stage
    Role.PROVER -> R.string.role_prover
    Role.HELPER -> R.string.role_helper
}

/** The factor that adds most to a role score, in words (Fit.kt). */
@StringRes
fun factorWord(f: Factor) = when (f) {
    Factor.SPEED -> R.string.fit_speed
    Factor.START -> R.string.fit_start
    Factor.MEMORY -> R.string.fit_memory
    Factor.COOL -> R.string.fit_cool
    Factor.POWER -> R.string.fit_power
    Factor.SCREEN -> R.string.fit_screen
    Factor.LINK -> R.string.fit_link
    Factor.LUCK -> R.string.fit_luck
    Factor.INDEPENDENCE -> R.string.fit_independence
}

/** PowerManager's thermal status, 0 to 6, in words. */
@StringRes
fun heatWord(thermal: Int) = when {
    thermal <= 0 -> R.string.heat_cool
    thermal == 1 -> R.string.heat_light
    thermal == 2 -> R.string.heat_warm
    thermal == 3 -> R.string.heat_hot
    else -> R.string.heat_too_hot
}

@StringRes
fun pathWord(path: PathKind) = when (path) {
    PathKind.LAN -> R.string.path_lan
    PathKind.WIFI_DIRECT -> R.string.path_direct
    PathKind.HOTSPOT -> R.string.path_hotspot
    PathKind.LOOPBACK -> R.string.path_loop
}

@Composable
fun linkWords(p: PhoneUi): String = when {
    p.isSelf -> stringResource(R.string.this_phone)
    p.path == null -> stringResource(R.string.path_none)
    p.rttMs == null -> stringResource(pathWord(p.path))
    else -> stringResource(R.string.path_with_delay, stringResource(pathWord(p.path)), p.rttMs)
}

@Composable
fun powerWords(s: NodeStatus): String =
    (if (s.batteryPct < 0) "" else stringResource(if (s.charging) R.string.battery_charging else R.string.battery, s.batteryPct) + ". ") + stringResource(heatWord(s.thermal))

/** What one phone measured while it ran the final version, as name and value. Only values the phone reported. */
@Composable
fun measured(m: Metrics): List<Pair<String, String>> = buildList {
    add(stringResource(R.string.loaded_in) to stringResource(R.string.in_ms, m.loadMs.toInt()))
    m.appPssKb?.let { add(stringResource(R.string.memory) to stringResource(R.string.in_mb, number((it / 1024).toDouble()))) }
        ?: m.jsHeapKb?.let { add(stringResource(R.string.memory_page) to stringResource(R.string.in_mb, number(it * 10 / 1024 / 10.0))) }
    m.thermalStatus?.let { t ->
        val heat = stringResource(heatWord(t))
        add(stringResource(R.string.heat) to (m.batteryTempC?.let { stringResource(R.string.heat_with_temp, heat, it.toInt()) } ?: heat))
    }
}

@Composable
fun stepWords(s: Step): String = when (s) {
    is Step.Tap -> stringResource(R.string.step_tap, plainId(s.target))
    is Step.Type -> stringResource(R.string.step_type, s.text, plainId(s.target))
    is Step.Select -> stringResource(R.string.step_select, s.value, plainId(s.target))
    is Step.Wait -> stringResource(R.string.step_wait, number(s.ms / 1000.0))
    Step.Reload -> stringResource(R.string.step_reload)
    is Step.ExpectText -> stringResource(R.string.step_text, plainId(s.target), s.contains)
    is Step.ExpectNumber -> stringResource(R.string.step_number, plainId(s.target), number(s.value))
    is Step.ExpectVisible -> stringResource(R.string.step_visible, plainId(s.target))
    is Step.ExpectHidden -> stringResource(R.string.step_hidden, plainId(s.target))
    is Step.ExpectCount -> if (s.count == 0) stringResource(R.string.step_hidden, plainId(s.target)) else pluralStringResource(R.plurals.step_count, s.count, plainId(s.target), s.count)
}

@StringRes
fun phaseWord(phase: Phase) = when (phase) {
    Phase.CHECKS -> R.string.doing_checks
    Phase.PLAN -> R.string.doing_plan
    Phase.BUILD -> R.string.doing_code
    Phase.PROVE -> R.string.doing_prove
    Phase.FIX -> R.string.doing_fix
    Phase.DONE -> R.string.proved
    Phase.STOPPED -> R.string.not_proved
}

@Composable
fun provedWords(done: Int, of: Int): String = pluralStringResource(R.plurals.proved_of, of, done, of)

@Composable
fun logWords(e: LogEntry, name: (NodeId) -> String): String = when (val v = e.event) {
    is JobEvent.Pinned -> stringResource(R.string.log_pinned, v.request)
    is JobEvent.ChecksReady -> pluralStringResource(R.plurals.log_checks, v.checks.size, name(v.by), v.checks.size)
    is JobEvent.Planned -> pluralStringResource(R.plurals.log_planned, v.steps.size, v.title, v.steps.size)
    is JobEvent.Built -> if (v.round == 0) stringResource(R.string.log_built, name(v.by), short(v.version))
        else stringResource(R.string.log_fix_built, name(v.by), v.round, short(v.version))
    is JobEvent.Proved -> v.proof.let { p ->
        val good = p.results.count { it.pass }
        when {
            p.pass -> stringResource(R.string.log_proved, name(p.by), short(p.version), p.results.size)
            good == p.results.size -> stringResource(R.string.log_proved_error, name(p.by), short(p.version))
            else -> stringResource(R.string.log_failed, name(p.by), short(p.version), good, p.results.size)
        }
    }
    is JobEvent.RaceStarted -> pluralStringResource(R.plurals.log_race, v.lanes.size, v.round, v.lanes.size)
    is JobEvent.FixKept -> if (v.lane < 0) stringResource(R.string.log_kept_old, short(v.version)) else stringResource(R.string.log_kept, name(v.by), short(v.version))
    is JobEvent.Disputed -> stringResource(R.string.log_disputed, name(v.by), plainId(v.checkId), said(v.reason))
    is JobEvent.LeadChanged -> stringResource(R.string.log_lead, name(v.to), name(v.from))
    is JobEvent.Done -> stringResource(R.string.log_done, short(v.version))
    is JobEvent.Stopped -> stringResource(R.string.log_stopped, said(v.why))
    is JobEvent.Styled -> stringResource(R.string.log_styled, accentName(v.theme.safe().accent))
    is JobEvent.Edited -> stringResource(R.string.log_edited, v.note)
    is JobEvent.ChecksSet -> stringResource(R.string.log_checks_set, said(v.note))
    is JobEvent.Linked -> stringResource(R.string.log_linked, v.repo)
    is JobEvent.Unlinked -> stringResource(R.string.log_unlinked)
    is JobEvent.Pushed -> stringResource(R.string.log_pushed, v.n)
    is JobEvent.Published -> stringResource(R.string.log_published, v.url)
    is JobEvent.CheckReviewed -> stringResource(
        when { !v.checkWrong -> R.string.log_reviewed_kept; v.new == null -> R.string.log_reviewed_dropped; else -> R.string.log_reviewed_fixed },
        name(v.by), checkTitle(v.old.title), said(v.reason),
    )
}

/** The runtime names the capability in English; anything it does not know is shown as it came. */
@Composable
fun capability(what: String): String = when (what.lowercase()) {
    "camera" -> stringResource(R.string.cap_camera)
    "microphone" -> stringResource(R.string.cap_microphone)
    "sensors", "motion sensors", "motion" -> stringResource(R.string.cap_sensors)
    else -> what
}

@Composable
fun lasted(ms: Long): String {
    val s = (ms / 1000).toInt()
    return if (s < 60) stringResource(R.string.seconds, s) else stringResource(R.string.minutes_seconds, s / 60, s % 60)
}

@Composable
fun clock(at: Long): String = DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_TIME)

@Composable
fun day(at: Long): String = DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
