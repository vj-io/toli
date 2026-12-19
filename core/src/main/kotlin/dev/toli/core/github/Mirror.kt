package dev.toli.core.github

import dev.toli.core.ToliJson
import dev.toli.core.job.AppBundle
import dev.toli.core.job.BASE_CSS_NAME
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.Proof
import dev.toli.core.job.VersionRow
import dev.toli.core.job.checksJson
import dev.toli.core.job.editProblem
import dev.toli.core.job.history
import dev.toli.core.job.styled

private const val ADDED_LINK = ".toli/added-link"
private const val OWN = ".toli/app/"
private const val LINK = """<link rel="stylesheet" href="$BASE_CSS_NAME">"""

/**
 * The files of one commit: the app as it is shown (with the theme stylesheet), the checks, a README and the newest proof of that version.
 * `.toli/added-link` is an empty marker when [styled] put the stylesheet link into index.html, so [bundleFromRepo] can take it out again.
 */
fun repoFiles(view: JobView, row: VersionRow, phone: String): Map<String, String> {
    val bundle = view.versions.getValue(row.version)
    val shown = styled(bundle, view.theme)
    val out = LinkedHashMap(shown.files)
    if (shown.files["index.html"] != bundle.files["index.html"]) out[ADDED_LINK] = ""
    // The app's own toli.css and checks.json would be overwritten below; they are kept where bundleFromRepo finds them.
    for (name in listOf(BASE_CSS_NAME, "checks.json")) bundle.files[name]?.let { out[".toli/app/$name"] = it }
    out["checks.json"] = checksJson(view.ui, view.live)
    val state = if (row.passed != null && row.of != null) "${row.passed}/${row.of} checks proved" else "not tested yet"
    out["README.md"] = "# ${view.title}\n\n${view.request}\n\nVersion ${row.n}, $state. Made with Toli.\n"
    view.proofs.lastOrNull { it.version == row.version }?.let { out[".toli/proof.json"] = ToliJson.encodeToString(Proof.serializer(), it) }
    return out
}

fun commitMessage(row: VersionRow, phone: String): String =
    "${row.note}\n\nToli-Version: ${row.version}\nToli-Phone: $phone" + if (row.model.isEmpty()) "" else "\nToli-Model: ${row.model}"

/** Rows above the newest one pushed that Toli made itself and that are not in [skip]. A row left behind by a later push is never sent. */
fun toPush(view: JobView, skip: Set<Int> = emptySet()): List<VersionRow> {
    val top = view.commits.keys.maxOrNull() ?: 0
    // A laptop edit is skipped only when it came after the newest link: rows taken from an older repository still go to this one.
    val linked = view.log.indexOfLast { it.event is JobEvent.Linked }
    val older = if (linked < 0) 0 else view.copy(log = view.log.subList(0, linked + 1)).history().size
    return view.history().filter { it.n > top && (it.from.isEmpty() || it.n <= older) && it.n !in skip }
}

/** What the app was before Toli added its files; the inverse of [repoFiles]. */
fun bundleFromRepo(files: Map<String, String>): AppBundle {
    val kept = files.filterKeys { it != BASE_CSS_NAME && it != "checks.json" && it != "README.md" && !it.startsWith(".toli/") }
    val html = kept["index.html"]
    val own = files.filterKeys { it.startsWith(OWN) }.mapKeys { it.key.removePrefix(OWN) }
    return AppBundle((if (ADDED_LINK in files && html != null) kept + ("index.html" to html.replaceFirst(LINK, "")) else kept) + own)
}

sealed interface Pull {
    /** Toli's own commit, or an edit already taken in: row [n] is on [commit]. */
    data class Record(val n: Int, val commit: String) : Pull
    data class Edit(val bundle: AppBundle, val note: String, val from: String) : Pull
    data class Refuse(val reason: String) : Pull
    data object Nothing : Pull
}

/** What the newest commit on GitHub means for the job. [ancestors] are the first parents of [head], nearest first. [skip] is what [toPush] is given. */
fun pullAction(view: JobView, head: CommitInfo, ancestors: List<String>, files: Map<String, String>, skip: Set<Int> = emptySet()): Pull {
    val known = view.commits.values.toSet() + view.base
    if (head.sha in known) return Pull.Nothing
    val rows = view.history()
    rows.firstOrNull { it.from == head.sha }?.let { return if (view.over) Pull.Record(it.n, head.sha) else Pull.Nothing }
    if (ancestors.none { it in known }) return Pull.Refuse("GitHub has commits Toli does not know. Toli only takes commits made on top of its own.")
    if (!view.over) return Pull.Nothing
    val bundle = bundleFromRepo(files)
    val top = view.commits.keys.maxOrNull() ?: 0
    // ancestors[0] is the head's parent, so the first known ancestor at index k means the head is the k-th (from 0) commit above it: the k-th row Toli would send.
    val k = ancestors.indexOfFirst { it in known }
    toPush(view, skip).getOrNull(k)?.takeIf { it.version == bundle.hash }?.let { return Pull.Record(it.n, head.sha) }
    rows.firstOrNull { it.n > top && it.version == bundle.hash }?.let { return Pull.Record(it.n, head.sha) }
    if (bundle.hash == view.current) rows.lastOrNull { it.version == bundle.hash }?.let { return Pull.Record(it.n, head.sha) }
    editProblem(bundle)?.let { return Pull.Refuse(it) }
    return Pull.Edit(bundle, "${head.message.lineSequence().first()} (from GitHub ${head.sha.take(7)})", head.sha)
}
