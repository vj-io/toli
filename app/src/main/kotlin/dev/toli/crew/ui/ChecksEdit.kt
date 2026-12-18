package dev.toli.crew.ui

import dev.toli.core.agent.CheckEdit
import dev.toli.core.agent.readCheckEdit
import dev.toli.core.job.MAX_RULES

// What the Checks screen and the House rules sheet do with typed text, without any drawing: tested on the JVM.

/** The reason a person's check is dropped with. */
const val REMOVED_BY_YOU = "Removed by you."

/** Admission's cap for one ChecksSet event: a longer text never reaches the other phones, so it is refused here with a reason. */
const val MAX_CHECKS_TEXT = 128_000

fun editChecks(text: String): CheckEdit =
    if (text.length > MAX_CHECKS_TEXT) CheckEdit.Refused(listOf("This text is over 128,000 characters, and that is the most the crew can take.")) else readCheckEdit(text)

/** The request that asks for a new check, or null when [text] is blank. */
fun addCheckRequest(text: String): String? = text.trim().ifEmpty { null }?.let { "Check that $it" }

/** The house rules as they are saved and sent: trimmed and cut to [MAX_RULES], like the engine does. */
fun cleanRules(text: String): String = text.trim().take(MAX_RULES)
