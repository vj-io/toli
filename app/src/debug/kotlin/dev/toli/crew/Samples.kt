package dev.toli.crew

import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.Role
import dev.toli.core.agent.Prompts
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.ImproveQueue
import dev.toli.core.job.Mistake
import dev.toli.core.job.Note
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.Lane
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Metrics
import dev.toli.core.job.NO_MODEL
import dev.toli.core.job.NO_SCREEN
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import dev.toli.core.link.PathKind
import dev.toli.core.sha256
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.CheckRow
import dev.toli.crew.ui.CrewUiState
import dev.toli.crew.ui.GitHubUi
import dev.toli.crew.ui.JobRow
import dev.toli.crew.ui.JobUi
import dev.toli.crew.ui.LaneUi
import dev.toli.crew.ui.Opening
import dev.toli.crew.ui.Over
import dev.toli.crew.ui.PairingUi
import dev.toli.crew.ui.PermissionAsk
import dev.toli.crew.ui.Phase
import dev.toli.crew.ui.PhoneUi
import dev.toli.crew.ui.PhotoUi
import dev.toli.crew.ui.VersionUi
import dev.toli.crew.ui.VoiceUi
import dev.toli.crew.ui.phoneName

/** One gallery entry. All names, numbers and texts here are made up to fill the screens. */
class Sample(val state: CrewUiState, val opening: Opening = Opening(), val step: Int? = null)

const val A = "a17a17a17a17a17a"
const val O = "10t10t10t10t10t1"
const val R3 = "3e3e3e3e3e3e3e3e"
private const val LONG_NAME = "Ananya's very old and slow spare phone 2" // 40 characters

private val now = System.currentTimeMillis()
private fun ago(minutes: Int) = now - minutes * 60_000L

private fun status(node: String, name: String, battery: Int, thermal: Int, charging: Boolean = false, brain: String? = null) =
    NodeStatus(node, name, if (node == O) "OnePlus CPH2413" else "samsung SM-A176B", 6000, 2100, battery, charging, thermal, brain = brain)

private fun phone(node: String, name: String, self: Boolean, vararg roles: Role, path: PathKind? = if (self) null else PathKind.LAN, rtt: Int? = if (self) null else 9, moves: Int = 0, doing: String = "", battery: Int = 64, thermal: Int = 0, charging: Boolean = false, brain: String? = null) =
    PhoneUi(node, name, self, roles.toList(), status(node, name, battery, thermal, charging, brain), path, rtt, moves, doing)

private val solo = listOf(phone(A, "Galaxy A17", true, Role.LEAD, Role.STAGE, Role.PROVER))
private val leadOf2 = listOf(phone(A, "Galaxy A17", true, Role.LEAD), phone(O, "OnePlus 10T", false, Role.STAGE, Role.PROVER, brain = "Gemma 4 E2B"))
private val proverOf2 = listOf(phone(A, "Galaxy A17", true, Role.STAGE, Role.PROVER), phone(O, "OnePlus 10T", false, Role.LEAD, brain = "Gemma 4 E2B"))
private val leadOf3 = listOf(phone(A, "Galaxy A17", true, Role.LEAD), phone(O, "OnePlus 10T", false, Role.PROVER), phone(R3, "Redmi Note 13", false, Role.STAGE, Role.HELPER, path = PathKind.WIFI_DIRECT, rtt = 4, moves = 2, battery = 23, thermal = 2))
private val stageOf3 = listOf(phone(A, "Galaxy A17", true, Role.STAGE), phone(O, "OnePlus 10T", false, Role.LEAD), phone(R3, "Redmi Note 13", false, Role.PROVER))

private const val REQUEST = "An expense splitter for my hostel room. I add who paid and how much. Show what each person owes."
private const val REQUEST_LONG = "An expense splitter for my hostel room with four people. I add the names first, then each expense with who paid, how much, what it was for and the date. Some expenses are only for two or three of us, so let me untick people. Show what each person owes or gets back, with the fewest payments needed to settle. Let me mark a payment as settled. Keep everything saved when I close the app, and use rupees with Indian commas."

private val checks = listOf(
    Check("c1", "An expense can be added", "I add who paid and how much", listOf(Step.Type("amount", "900"), Step.Select("payer", "Riya"), Step.Tap("add-expense"), Step.ExpectCount("expense-row", 1))),
    Check("c2", "The total is right", "how much", listOf(Step.Type("amount", "900"), Step.Tap("add-expense"), Step.Type("amount", "600"), Step.Tap("add-expense"), Step.ExpectNumber("total", 1500.0))),
    Check("c3", "Each person owes an equal share", "Show what each person owes", listOf(Step.Type("amount", "3000"), Step.Select("payer", "Riya"), Step.Tap("add-expense"), Step.ExpectNumber("owes#2", 750.0))),
    Check("c4", "Expenses are still there after a restart", "Keep everything saved", listOf(Step.Type("amount", "900"), Step.Tap("add-expense"), Step.Reload, Step.ExpectCount("expense-row", 1))),
    Check("c5", "An empty amount is refused", "how much", listOf(Step.Tap("add-expense"), Step.ExpectVisible("amount-error"), Step.ExpectCount("expense-row", 0))),
    Check("c6", "An expense can be removed", "I add who paid", listOf(Step.Type("amount", "900"), Step.Tap("add-expense"), Step.Tap("remove"), Step.ExpectHidden("remove"))),
)
val shotHash = sha256("shot")
private fun ok(id: String) = CheckResult(id, true, ms = 640, shot = shotHash)
private val wrongShare = CheckResult("c3", false, 3, "750", "700", 900, sha256("shot of the broken app"))
val brokenShot = wrongShare.shot!!
private val v1 = sha256("version 1"); private val v2 = sha256("version 2"); private val v3 = sha256("version 3")

private fun rows(done: Int, running: Int? = null, fail: String? = null, by: String = "OnePlus 10T") =
    checks.mapIndexed { i, c -> CheckRow(c, i == running, if (i < done) (if (c.id == fail) wrongShare else ok(c.id)) else null, if (i < done) by else null) }

private val metrics = Metrics(loadMs = 312, appPssKb = 148_000, slowFrames = 2, frames = 840, thermalStatus = 0, batteryTempC = 33.4f, widthPx = 1080, heightPx = 2340)
private fun proof(v: String, by: String, device: String, fail: Boolean = false) =
    Proof(v, by, "$device (${if (by == O) "OnePlus CPH2413" else "samsung SM-A176B"})", checks.map { if (fail && it.id == "c3") wrongShare else ok(it.id) }, metrics.copy(loadMs = if (by == O) 188 else 312, thermalStatus = if (by == O) 1 else 0), shot = shotHash)

private val lane1 = Lane(0, A, Prompts.STRATEGIES[0])
private val lane2 = Lane(1, O, Prompts.STRATEGIES[1])
private val lane3 = Lane(2, R3, Prompts.STRATEGIES[2])

private fun log(vararg events: Pair<String, JobEvent>): List<LogEntry> {
    val out = mutableListOf<LogEntry>()
    events.forEachIndexed { i, (node, e) -> out += LogEntry("j1", i, 1, ago(6) + i * 21_000L, node, out.lastOrNull()?.hash ?: "", e) }
    return out
}
private fun built(v: String, by: String, round: Int = 0, lane: Int = 0) = by to JobEvent.Built(v, AppBundle(mapOf("index.html" to "<p>$v")), by, "", "Gemma 4 E2B", 48_000, round, lane)
private val fullLog = log(
    A to JobEvent.Pinned(REQUEST, sha256(REQUEST)), O to JobEvent.ChecksReady(O, emptyList(), checks, "Gemma 4 E2B", 9_000),
    A to JobEvent.Planned("Hostel splitter", listOf("", "", "", ""), "Gemma 4 E2B", 4_000), built(v1, A), O to JobEvent.Proved(proof(v1, O, "OnePlus 10T", true)),
    A to JobEvent.RaceStarted(1, v1, listOf(lane1, lane2)), built(v2, A, 1, 0), built(v3, O, 1, 1), O to JobEvent.Proved(proof(v3, O, "OnePlus 10T")),
    A to JobEvent.FixKept(1, v3, 1, O), A to JobEvent.LeadChanged(A, O, "battery low"), O to JobEvent.Done(v3),
)

val code = """
function shares(expenses, people) {
  const owed = new Map(people.map(p => [p.id, 0]));
  for (const e of expenses) {
    const each = Math.round(e.amount * 100 / e.for.length);
    for (const id of e.for) owed.set(id, owed.get(id) + each);
    owed.set(e.paidBy, owed.get(e.paidBy) - e.amount * 100);
  }
  return owed;
}

function render() {
  const total = state.expenses.reduce((sum, e) => sum + e.amount, 0);
  byId('total').textContent = rupees(total);
  for (const p of state.people) {
    const row = document.createElement('li');
    row.dataset.testid = 'owes';
""".trimIndent()

private val plan = listOf("A list of room-mates that can be changed", "A form for an expense: amount, who paid, for whom", "Work out what each person owes", "Save everything on the phone")

private fun job(phase: Phase, checks: List<CheckRow> = rows(0), version: String? = null, plan: List<String> = Samples.planIf(phase), request: String = REQUEST, title: String = "Hostel splitter", round: Int = 0, lanes: List<LaneUi> = emptyList(), proofs: List<Proof> = emptyList(), log: List<LogEntry> = fullLog, why: String? = null) =
    JobUi("j1", request, sha256(request), title, phase, plan, if (phase == Phase.BUILD) code else "", if (phase == Phase.BUILD) "app.js" else "", checks, version, round, lanes, proofs, log, why,
        startedAt = if (phase == Phase.DONE || phase == Phase.STOPPED) ago(6) else now - 134_000, endedAt = if (phase == Phase.DONE || phase == Phase.STOPPED) ago(6) + 192_000 else null)

private val history = listOf(
    JobRow("j1", "Hostel splitter", Phase.DONE, ago(12), 6, 6),
    JobRow("j2", "Tuition fees", Phase.BUILD, ago(2), 0, 5),
    JobRow("j3", "Water reminder with a daily count and a very long title that does not fit on one line", Phase.STOPPED, ago(60 * 26), 3, 5),
)
private val cloud = BrainUi.Ready("gemini-2.5-flash", false)
private val local = BrainUi.Ready("Gemma 4 E2B", true)

/** The job as it was after [step] lines of its log: what the controller does while the user drags, in short form. */
fun asOf(job: JobUi, step: Int?): JobUi {
    if (step == null) return job
    val seen = fullLog.take(step).map { it.event }
    val proofs = seen.filterIsInstance<JobEvent.Proved>().map { it.proof }
    val race = seen.filterIsInstance<JobEvent.RaceStarted>().lastOrNull()
    return job.copy(
        replay = step, plan = if (seen.any { it is JobEvent.Planned }) plan else emptyList(), version = seen.filterIsInstance<JobEvent.Built>().lastOrNull()?.version, proofs = proofs, round = race?.round ?: 0,
        checks = if (step < 2) emptyList() else checks.map { c -> CheckRow(c, result = proofs.lastOrNull()?.results?.firstOrNull { it.checkId == c.id }, by = proofs.lastOrNull()?.device?.let(::phoneName)) },
        lanes = race?.lanes.orEmpty().map { l -> LaneUi(l, if (l.node == A) "Galaxy A17" else "OnePlus 10T", "") },
        phase = when (seen.last()) { is JobEvent.Pinned -> Phase.CHECKS; is JobEvent.ChecksReady -> Phase.PLAN; is JobEvent.Planned -> Phase.BUILD; is JobEvent.Done -> Phase.DONE; is JobEvent.Built -> if (race == null) Phase.PROVE else Phase.FIX; else -> Phase.FIX },
    )
}

object Samples {
    fun planIf(phase: Phase) = if (phase == Phase.CHECKS || phase == Phase.PLAN) emptyList() else plan
    private fun of(phones: List<PhoneUi>, lead: String? = A, brain: BrainUi = cloud, job: JobUi? = null, pairing: PairingUi = PairingUi.Idle, voice: VoiceUi = VoiceUi(), notice: String? = null, history: List<JobRow> = emptyList()) =
        CrewUiState(A, "Galaxy A17", phones, lead, brain, pairing, job, history, voice, notice)

    private val failed = rows(6, fail = "c3")
    private val bad = proof(v1, O, "OnePlus 10T", true)
    private val lanes2 = listOf(LaneUi(lane1, "Galaxy A17", "Writing app.js"), LaneUi(lane2, "OnePlus 10T", "Tested", 5, 6))
    private val html1 = "<h1>Hostel splitter</h1>\n<ul id=\"owes\"></ul>"
    private val html3 = "<h1>Hostel splitter</h1>\n<ul id=\"owes\" class=\"big\"></ul>\n<!-- total -->"
    private val soloDone = job(Phase.DONE, rows(6, by = "Galaxy A17"), v3, proofs = listOf(proof(v1, A, "Galaxy A17", true), proof(v3, A, "Galaxy A17"))).copy(
        history = listOf(
            VersionUi(1, v1, "First build", "gemini-2.5-flash", ago(10), 4, 6, mapOf("index.html" to html1)),
            VersionUi(2, v3, "Fix the shares", "", ago(8), 6, 6, mapOf("index.html" to html3, "app.js" to "const owed = new Map();\n// shares\nreturn owed;")),
        ),
        files = mapOf("index.html" to html1, "app.js" to "const owed = new Map();\n// shares\nreturn owed;"),
    )
    /** Linked; version 1 is on GitHub, version 2 is not yet. */
    private val linked = soloDone.copy(repo = "octocat/hostel-splitter", commits = mapOf(1 to "4f9c2a17be0d93c1e8a5f6b2d7c4e9a1b3f8d2c6"))
    private val pair = Opening(Over.PAIR)
    private const val QR = "toli://join?v=1&n=10t10t10t10t10t1&c=5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d&a=172.20.10.4:41873&t=Q2hhbmdlTWVQbGVhc2VPbmNl"

    val all: Map<String, Sample> = linkedMapOf(
        "home_new" to Sample(of(solo, null, BrainUi.None)),
        "home_examples" to Sample(of(solo, null, BrainUi.None, history = history.take(1).map { it.copy(example = true) } + history[2].copy(example = true))),
        "home" to Sample(of(leadOf2, history = history)),
        "home_long" to Sample(of(listOf(solo[0].copy(name = LONG_NAME), leadOf2[1].copy(name = LONG_NAME)), history = history), Opening(text = REQUEST_LONG)),
        "home_voice" to Sample(of(solo, null, voice = VoiceUi(true, "an expense splitter for")), Opening(text = "An expense splitter for")),
        "home_voice_error" to Sample(of(solo, null, voice = VoiceUi(error = "This phone has no speech service. Type your request instead."))),
        "home_photo" to Sample(of(solo, null, local).copy(photo = PhotoUi(reading = true)), Opening(text = "A milk register.")),
        "home_downloading" to Sample(of(solo, null, BrainUi.Downloading("Gemma 4 E2B", 812, 2482))),
        "home_loading" to Sample(of(solo, null, BrainUi.Loading("Gemma 4 E2B"))),
        "home_failed" to Sample(of(solo, null, BrainUi.Failed("The API key was refused. Check the key."))),
        "home_notice" to Sample(of(solo, null, local, notice = "Redmi Note 13 left the crew. Its work went to this phone.")),
        "home_webview" to Sample(of(solo, null, BrainUi.None).copy(webView = "Android System WebView on this phone is version 140.0.7339.207, and Toli needs 152 or newer. Update it in the Play Store.")),
        "home_four" to Sample(of(leadOf3 + phone("f4", "Pixel 8a", false, Role.HELPER) + phone("f5", "Moto G85", false, Role.HELPER))),

        "github_signed_out" to Sample(of(solo, null, BrainUi.None).copy(github = GitHubUi(deviceFlow = true)), Opening(Over.GITHUB)),
        "github_signed_in" to Sample(of(solo, null, BrainUi.None).copy(github = GitHubUi(login = "octocat")), Opening(Over.GITHUB)),
        "github_code" to Sample(of(solo, null, BrainUi.None).copy(github = GitHubUi(code = "WDJB-MJHT", waiting = true, deviceFlow = true)), Opening(Over.GITHUB)),
        "github_job" to Sample(of(solo, job = soloDone).copy(github = GitHubUi(login = "octocat")), Opening(Over.GITHUB)),
        "github_linked" to Sample(of(solo, job = linked).copy(github = GitHubUi(login = "octocat")), Opening(Over.GITHUB)),
        "github_held" to Sample(of(solo, job = linked).copy(github = GitHubUi(login = "octocat", notes = mapOf("j1" to "GitHub has commits Toli does not know. Toli only takes commits made on top of its own."))), Opening(Over.GITHUB)),
        "github_read_only" to Sample(of(leadOf2, job = linked).copy(github = GitHubUi(deviceFlow = true)), Opening(Over.GITHUB)),
        "github_publish" to Sample(of(solo, job = linked.copy(canPublish = true)).copy(github = GitHubUi(login = "octocat")), Opening(Over.GITHUB)),
        "github_published" to Sample(of(leadOf2, job = linked.copy(pageUrl = "https://octocat.github.io/hostel-splitter/")).copy(github = GitHubUi(deviceFlow = true)), Opening(Over.GITHUB)),
        "model_new" to Sample(of(solo, null, BrainUi.None), Opening(Over.MODEL, REQUEST, true)),
        "model_downloading" to Sample(of(solo, null, BrainUi.Downloading("Gemma 4 E2B", 812, 2482)), Opening(Over.MODEL)),
        "model_paused" to Sample(of(solo, null, BrainUi.Downloading("Gemma 4 E2B", 812, 2482, true)), Opening(Over.MODEL)),
        "model_loading" to Sample(of(solo, null, BrainUi.Loading("Gemma 4 E2B")), Opening(Over.MODEL)),
        "model_ready" to Sample(of(solo, null, cloud), Opening(Over.MODEL, REQUEST, true)),
        "model_borrow" to Sample(of(leadOf2, O, BrainUi.None), Opening(Over.MODEL, REQUEST, true)),
        "model_failed" to Sample(of(solo, null, BrainUi.Failed("The API key was refused. Check the key.")), Opening(Over.MODEL)),

        "job_checks" to Sample(of(leadOf2, job = job(Phase.CHECKS, emptyList(), title = ""))),
        "job_plan" to Sample(of(leadOf2, job = job(Phase.PLAN, title = ""))),
        "job_writing" to Sample(of(leadOf2, job = job(Phase.BUILD))),
        "job_proving" to Sample(of(leadOf2, job = job(Phase.PROVE, rows(3, 3, "c3"), v1))),
        "job_proving_step" to Sample(of(leadOf3, job = job(Phase.PROVE, rows(2, 2), v1)), step = 1),
        "job_fixing" to Sample(of(leadOf2, job = job(Phase.FIX, failed, v1, round = 1, lanes = lanes2, proofs = listOf(bad)))),
        "job_fixing_three" to Sample(of(leadOf3, job = job(Phase.FIX, failed, v1, round = 2, lanes = lanes2 + LaneUi(lane3, "Redmi Note 13", "Testing"), proofs = listOf(bad)))),
        "job_kept" to Sample(of(leadOf2, job = job(Phase.FIX, rows(6), v3, round = 1, lanes = listOf(lanes2[0].copy(state = "Stopped"), lanes2[1].copy(passed = 6, kept = true)), proofs = listOf(bad, proof(v3, O, "OnePlus 10T"))))),
        "job_app_error" to Sample(of(leadOf2, job = job(Phase.FIX, rows(6), v1, round = 1, lanes = lanes2, proofs = listOf(proof(v1, O, "OnePlus 10T").copy(consoleErrors = listOf("TypeError: Cannot read properties of undefined (reading 'amount') at app.js:41")))))),
        "job_solo" to Sample(of(solo, job = job(Phase.BUILD))),
        "job_solo_loading" to Sample(of(solo, brain = BrainUi.Loading("Gemma 4 E2B"), job = job(Phase.CHECKS, emptyList(), title = ""))),
        "job_no_model" to Sample(of(solo, brain = BrainUi.Failed("The limit or credit of the model service is used up. Try again later or choose another model."), job = job(Phase.BUILD))),
        "job_waiting" to Sample(of(leadOf2.map { it.copy(doing = if (it.isSelf) "Waiting" else "Showing the app") }, job = job(Phase.FIX, failed, v1, round = 1, proofs = listOf(bad), why = NO_MODEL))),
        "job_paused" to Sample(of(solo, job = job(Phase.BUILD, rows(0), why = "You left the crew that was working on this."))),
        "job_lane_testing" to Sample(of(leadOf2.map { it.copy(doing = "Trying a fix") }, job = job(Phase.FIX, failed, v1, round = 1, lanes = listOf(lanes2[0].copy(state = "Testing the fix", passed = 2, of = 6), lanes2[1].copy(state = "Not fixed yet")), proofs = listOf(bad)))),
        "job_long" to Sample(of(listOf(leadOf2[0].copy(name = LONG_NAME), leadOf2[1].copy(name = LONG_NAME)), job = job(Phase.FIX, failed, v1, request = REQUEST_LONG, round = 1, lanes = lanes2.map { it.copy(phone = LONG_NAME) }, proofs = listOf(bad)))),
        "job_follow" to Sample(of(proverOf2, O, BrainUi.None, job(Phase.CHECKS, emptyList(), title = ""))),

        "stage_empty" to Sample(of(stageOf3, O, BrainUi.None, job(Phase.BUILD))),
        "stage_live" to Sample(of(stageOf3, O, BrainUi.None, job(Phase.FIX, failed, v1, round = 1, lanes = listOf(LaneUi(lane2, "OnePlus 10T", "Writing")), proofs = listOf(bad)))),
        "stage_proven" to Sample(of(stageOf3, O, BrainUi.None, soloDone)),

        "prover_running" to Sample(of(proverOf2, O, BrainUi.None, job(Phase.PROVE, rows(2, 2), v1)), step = 2),
        "prover_no_step" to Sample(of(proverOf2, O, BrainUi.None, job(Phase.PROVE, rows(2, 2), v1))),
        "prover_failed" to Sample(of(proverOf2, O, BrainUi.None, job(Phase.PROVE, rows(3, fail = "c3"), v1))),
        "prover_passed" to Sample(of(proverOf2, O, BrainUi.None, job(Phase.PROVE, rows(6), v1))),
        "prover_solo" to Sample(of(solo, job = job(Phase.PROVE, rows(4, 4, "c3", "Galaxy A17"), v1)), step = 1),
        "prover_paused" to Sample(of(solo, job = job(Phase.PROVE, rows(4, 4, "c3", "Galaxy A17"), v1, why = "This phone cannot store the next step: No space left on device")), step = 1),

        "card_proven" to Sample(of(solo, job = soloDone)),
        "card_phone" to Sample(of(solo, job = soloDone.copy(phone = true))),
        "card_phone_off" to Sample(of(solo, job = soloDone.copy(phone = false))),
        "card_improve" to Sample(of(solo, job = soloDone.copy(improve = ImproveQueue(listOf(
            Mistake(Mistake.Kind.ERROR, "TypeError: Cannot read properties of undefined (reading 'amount') (app.js:41)", seen = 3),
            Mistake(Mistake.Kind.REPORT, "add a search box for names"),
        ))))),
        "card_improving" to Sample(of(solo, job = soloDone.copy(improve = ImproveQueue(listOf(Mistake(Mistake.Kind.REPORT, "add a search box for names")), dev.toli.core.job.ImproveRun(0, "h", emptyList(), 0))))),
        "card_improved" to Sample(of(solo, job = soloDone.copy(improve = ImproveQueue(note = Note(true, 2, listOf("add a search box for names"), 6))))),
        "card_improve_kept" to Sample(of(solo, job = soloDone.copy(improve = ImproveQueue(listOf(Mistake(Mistake.Kind.REPORT, "add a search box for names")), note = Note(false, why = "3 rounds of fixes did not pass every check."))))),
        "card_cost" to Sample(of(solo, job = soloDone.copy(cost = dev.toli.core.model.AppCost(38_000, 9_000, 0.05, 0)))),
        "card_breakages" to Sample(of(solo, job = soloDone.copy(proofs = soloDone.proofs.dropLast(1) + soloDone.proofs.last().copy(strength = dev.toli.core.prove.Strength(6, 0, listOf("save", "filter", "math", "compare", "number", "click")))))),
        "card_breakages_skipped" to Sample(of(solo, job = soloDone.copy(proofs = soloDone.proofs.dropLast(1) + soloDone.proofs.last().copy(strength = dev.toli.core.prove.Strength(1, 1, skipped = 5))))),
        "card_tokens" to Sample(of(solo, job = soloDone.copy(cost = dev.toli.core.model.AppCost(38_000, 9_000, 0.0, 3)))),
        "card_versions" to Sample(of(solo, job = soloDone), Opening(Over.VERSIONS)),
        "card_versions_linked" to Sample(of(solo, job = linked), Opening(Over.VERSIONS)),
        "card_code" to Sample(of(solo, job = soloDone), Opening(Over.CODE)),
        "card_two" to Sample(of(leadOf2, job = soloDone.copy(proofs = listOf(bad, proof(v3, O, "OnePlus 10T"), proof(v3, A, "Galaxy A17"))))),
        "card_stopped" to Sample(of(leadOf2, job = job(Phase.STOPPED, failed, v1, proofs = listOf(bad), why = "3 rounds of fixes did not pass every check."))),
        "card_change_failed" to Sample(of(leadOf2, job = job(Phase.STOPPED, failed, v3, proofs = listOf(bad), why = "3 rounds of fixes did not pass every check.").copy(proven = v1))),
        "card_waiting" to Sample(of(solo, job = soloDone.copy(proven = v3, why = NO_SCREEN))),
        "card_stopped_early" to Sample(of(solo, job = job(Phase.STOPPED, emptyList(), plan = emptyList(), title = "", why = "You stopped it."))),
        "card_celebrate" to Sample(of(solo, job = soloDone), Opening(celebrate = true)),
        "card_replay" to Sample(of(leadOf2, job = asOf(soloDone, 5))),
        "card_again" to Sample(of(solo, job = soloDone.copy(checks = rows(2, 2, by = "Galaxy A17"))), step = 1),
        "card_again_other" to Sample(of(leadOf2, job = soloDone.copy(checks = rows(2, 2))), step = 1),
        "card_again_failed" to Sample(of(solo, job = soloDone.copy(checks = rows(6, fail = "c3", by = "Galaxy A17"), proofs = soloDone.proofs + proof(v3, A, "Galaxy A17", true)))),
        "card_long" to Sample(of(leadOf2, job = soloDone.copy(request = REQUEST_LONG, title = "Hostel expense splitter for four room-mates", proofs = listOf(bad, proof(v3, O, LONG_NAME), proof(v3, A, "Galaxy A17"))))),

        "pair_starting" to Sample(of(solo, pairing = PairingUi.Starting), pair),
        "pair_host" to Sample(of(solo, pairing = PairingUi.Showing(QR, "", emptyList())), pair),
        "pair_joined" to Sample(of(leadOf3, pairing = PairingUi.Showing(QR, "", listOf("OnePlus 10T", LONG_NAME))), pair),
        "pair_scan" to Sample(of(solo, pairing = PairingUi.Scanning), pair),
        "pair_joining" to Sample(of(solo, pairing = PairingUi.Joining("OnePlus 10T", "")), pair),
        "pair_joining_code" to Sample(of(solo, pairing = PairingUi.Joining("OnePlus 10T", "If OnePlus 10T shows the same four digits, tap Yes on that phone.", "4827")), pair),
        "pair_confirm" to Sample(of(solo, pairing = PairingUi.Confirm("OnePlus 10T", "4827")), pair),
        "pair_ask" to Sample(of(solo), pair),
        "pair_linking" to Sample(of(solo, pairing = PairingUi.Starting), Opening(Over.PAIR, linking = "OnePlus 10T")),
        "pair_linked" to Sample(of(leadOf2), Opening(Over.PAIR, before = listOf(A))),
        "pair_linked_two" to Sample(of(leadOf2 + phone(R3, LONG_NAME, false, Role.STAGE)), Opening(Over.PAIR, before = listOf(A))),
        "pair_failed" to Sample(of(solo, pairing = PairingUi.Failed("Could not join OnePlus 10T. OnePlus 10T does not answer. Could not join over Wi-Fi Direct: the other phone was not found")), pair),

        "phones" to Sample(of(leadOf3), Opening(Over.PHONES)),
        "phones_away" to Sample(of(listOf(leadOf2[0], leadOf2[1].copy(name = LONG_NAME, path = null, rttMs = null)), job = job(Phase.PROVE, rows(3, 3), v1)), Opening(Over.PHONES)),
        "ask_change" to Sample(of(leadOf2, job = soloDone), Opening(Over.CHANGE)),
        "ask_stop" to Sample(of(leadOf2, job = job(Phase.BUILD)), Opening(Over.STOP)),
        "check_problem" to Sample(of(leadOf2, job = job(Phase.FIX, failed, v1, round = 1, lanes = lanes2, proofs = listOf(bad))), Opening(check = "c3")),
        "check_proved" to Sample(of(leadOf2, job = job(Phase.FIX, failed, v1, round = 1, lanes = lanes2, proofs = listOf(bad))), Opening(check = "c1")),
        "check_testing" to Sample(of(leadOf2, job = job(Phase.PROVE, rows(3, 3, "c3"), v1)), Opening(check = "c4"), 2),
        "check_kept" to Sample(of(leadOf2, job = job(Phase.BUILD, checks.map { CheckRow(it.copy(source = "regression")) })), Opening(check = "c2")),
        "ask_leave" to Sample(of(leadOf2), Opening(Over.LEAVE)),
        "permission" to Sample(of(leadOf2, job = soloDone).copy(permissionAsk = PermissionAsk("Hostel splitter", "camera"))),
        "log" to Sample(of(leadOf2, job = soloDone), Opening(Over.LOG)),
        "log_broken" to Sample(of(leadOf2, job = soloDone.copy(log = fullLog - fullLog[4])), Opening(Over.LOG)),
        "log_empty" to Sample(of(leadOf2, job = soloDone.copy(log = emptyList())), Opening(Over.LOG)),
    )
}
