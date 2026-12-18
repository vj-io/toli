package dev.toli.crew

import android.graphics.Bitmap
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.toli.core.job.JobEvent
import dev.toli.core.model.LocalModels
import dev.toli.crew.model.LocalModel
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.PairingUi
import dev.toli.crew.ui.Phase
import dev.toli.crew.ui.ended
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A whole job on one phone through the real app, with a real model. Runs only with
 * `-e toliUrl http://localhost:8791/v1` or `-e toliUrl local`, and optionally `-e toliAsk <base64 of the request>`.
 * Screenshots of every phase land in files/shots.
 *
 * With two phones, run it on both: `-e toliCrew host` pairs first and then asks, `-e toliCrew join -e toliInvite <text>` joins and helps.
 * `-e toliCrew alone` leaves the crew first. `-e toliCheap <model>` sets a cheaper model for checks and first versions on the same address.
 * The host prints its invitation as "invite <text>". Both phones must end with the same finished job.
 */
@RunWith(AndroidJUnit4::class)
class JobTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()

    @Test fun aRequestBecomesAProvenApp() {
        val url = args.getString("toliUrl")
        assumeNotNull(url)
        val request = args.getString("toliAsk")?.let { String(Base64.decode(it, Base64.DEFAULT)) }
            ?: "Split a restaurant bill between friends. I enter the bill and the number of people and see what each person pays. Let me add a tip in percent."
        val toli = (ins.targetContext.applicationContext as Toli).let { app -> lateinit var c: Controller; ins.runOnMainSync { c = app.controller }; c }
        ActivityScenario.launch(MainActivity::class.java).use {
            val crew = args.getString("toliCrew")
            if (url != "none") ins.runOnMainSync { if (url == "local") { when (args.getString("toliModel")) { "E4B" -> toli.brains.useLocal(LocalModels.E4B); "E2B" -> toli.brains.useLocal(LocalModels.E2B); else -> toli.useLocalModel() } } else { toli.setCheapModel(args.getString("toliCheap").orEmpty()); toli.setCloudModel(url!!, args.getString("toliModel") ?: "codex", "none") } }
            if (url != "none") waitFor(120_000) { toli.state.value.brain is BrainUi.Ready }
            // An arm of a bench: `-e toliGpu yes|no` forces the backend, `-e toliGpuSpec yes|no` speculative decoding on the GPU.
            val local = toli.brains.client as? LocalModel
            args.getString("toliGpu")?.let { local!!.forceGpu = it == "yes" }
            args.getString("toliGpuSpec")?.let { local!!.gpuSpec = it == "yes" }
            Log.i("ToliTest", "arm ${args.getString("toliArm")} model ${local?.spec?.id} forceGpu ${local?.forceGpu} gpuSpec ${local?.gpuSpec} verdict ${local?.gpuVerdict} specMode ${local?.specMode}")
            for (old in toli.state.value.history.filterNot { it.phase.ended }) { // A run that was cut off leaves its job behind.
                ins.runOnMainSync { toli.openJob(old.id); toli.stopJob() }
                waitFor(60_000) { toli.state.value.history.first { it.id == old.id }.phase.ended }
            }
            ins.runOnMainSync { toli.closeJob() }
            shot("home")
            // A crew uses its best model, whoever has it. Alone, the model of this phone has to do all the work.
            if (crew == "alone") { ins.runOnMainSync { toli.leaveCrew() }; waitFor(10_000) { toli.state.value.phones.size <= 1 } }
            if (crew == "join") return@use help(toli)
            if (crew == "host") host(toli)
            if (crew == null && args.getString("toliGpu") != null) assumeTrue("in a crew: not a one-phone job", toli.state.value.phones.size <= 1) // never leaves a crew
            ins.runOnMainSync { toli.ask(request) }
            waitFor(5_000) { toli.state.value.job != null }
            Log.i("ToliTest", "job ${toli.state.value.job!!.id}")
            val sent = TrafficStats.getUidTxBytes(Process.myUid()); val received = TrafficStats.getUidRxBytes(Process.myUid())
            val start = SystemClock.elapsedRealtime()
            var last = ""
            waitFor(args.getString("toliMinutes")?.toLong()?.times(60_000) ?: 900_000) {
                val job = toli.state.value.job ?: return@waitFor false
                val now = "${job.phase} round ${job.round} proofs ${job.proofs.size}"
                if (now != last) { last = now; Log.i("ToliTest", "${(SystemClock.elapsedRealtime() - start) / 1000} s $now ${job.why.orEmpty()}"); SystemClock.sleep(1_200); shot(now.replace(' ', '-').lowercase()) }
                job.phase.ended
            }
            val job = toli.state.value.job!!
            job.log.forEach { e ->
                val t = (e.at - job.log.first().at) / 1000
                Log.i("ToliTest", "log $t s ${e.event.javaClass.simpleName} " + when (val v = e.event) {
                    is JobEvent.ChecksReady -> "${v.ms} ms " + v.checks.joinToString(" | ") { it.title }
                    is JobEvent.Planned -> "${v.title}: ${v.steps}"
                    is JobEvent.Built -> "round ${v.round} lane ${v.lane} ${v.ms} ms ${v.bundle.files.mapValues { it.value.length }} ${v.note}"
                    is JobEvent.Proved -> "${v.proof.results.count { it.pass }}/${v.proof.results.size} ${v.proof.results.filter { !it.pass }.map { "${it.checkId} step ${it.failedStep}: expected ${it.expected}, got ${it.got}" }} ${v.proof.consoleErrors} ${v.proof.metrics}"
                    is JobEvent.Stopped -> v.why
                    else -> ""
                })
            }
            shot("end")
            Log.i("ToliTest", "model at the end: ${local?.stats?.value}")
            Log.i("ToliTest", "network during the job: ${TrafficStats.getUidTxBytes(Process.myUid()) - sent} bytes sent, ${TrafficStats.getUidRxBytes(Process.myUid()) - received} received")
            assertEquals(job.why, Phase.DONE, job.phase)
            assertTrue(job.proofs.any { it.version == job.version && it.pass })
            if (url == "local") job.log.map { it.event }.filterIsInstance<JobEvent.Built>().forEach { assertTrue("written by ${it.model}", "on this phone" in it.model) }

            ins.runOnMainSync { toli.replay(1) } // back to the moment after the request was pinned
            waitFor(5_000) { toli.state.value.job?.replay == 1 }
            toli.state.value.job!!.let { assertEquals(Phase.CHECKS, it.phase); assertTrue(it.checks.isEmpty() && it.version == null) }
            ins.runOnMainSync { toli.replay(null) }
            waitFor(5_000) { toli.state.value.job?.phase == Phase.DONE }
        }
    }

    private fun host(toli: Controller) {
        val start = SystemClock.elapsedRealtime()
        ins.runOnMainSync { toli.hostCrew() }
        waitFor(60_000) { toli.state.value.pairing is PairingUi.Showing }
        Log.i("ToliTest", "invite ${(toli.state.value.pairing as PairingUi.Showing).qr}")
        Log.i("ToliTest", "invitation shown after ${SystemClock.elapsedRealtime() - start} ms")
        shot("invite")
        waitFor(180_000) { toli.state.value.pairing is PairingUi.Confirm }
        val asked = SystemClock.elapsedRealtime()
        Log.i("ToliTest", "code ${(toli.state.value.pairing as PairingUi.Confirm).code}")
        shot("confirm")
        ins.runOnMainSync { toli.confirmPair(true) }
        waitFor(30_000) { toli.state.value.phones.size == 2 && toli.state.value.phones.all { it.isSelf || it.path != null } }
        Log.i("ToliTest", "linked after ${SystemClock.elapsedRealtime() - asked} ms: ${toli.state.value.phones.map { "${it.name} ${it.roles} ${it.path} ${it.rttMs}" }}")
        shot("linked")
        ins.runOnMainSync { toli.cancelPairing() }
    }

    /** The phone that joins: it must open the crew's job by itself and end with the same finished version. */
    private fun help(toli: Controller) {
        ins.runOnMainSync { toli.joinWith(args.getString("toliInvite")!!) }
        waitFor(90_000) { (toli.state.value.pairing as? PairingUi.Joining)?.code != null || toli.state.value.pairing is PairingUi.Failed }
        Log.i("ToliTest", "joining: ${toli.state.value.pairing}")
        shot("joining")
        waitFor(60_000) { toli.state.value.phones.size == 2 }
        var last = ""
        waitFor(900_000) {
            val job = toli.state.value.job ?: return@waitFor false
            val now = "${job.phase} round ${job.round} proofs ${job.proofs.size}"
            if (now != last) { last = now; Log.i("ToliTest", now); SystemClock.sleep(1_200); shot(now.replace(' ', '-').lowercase()) }
            job.phase.ended
        }
        toli.state.value.job!!.let { job ->
            Log.i("ToliTest", "helped: version ${job.version} proved by ${job.proofs.map { it.device }}, roles ${toli.state.value.phones.map { "${it.name} ${it.roles} ${it.path}" }}")
            assertEquals(job.why, Phase.DONE, job.phase)
        }
        SystemClock.sleep(3_000) // the last answers still have to reach the Lead
    }

    private fun waitFor(ms: Long, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!done()) { assertTrue("not within $ms ms", SystemClock.elapsedRealtime() < end); SystemClock.sleep(200) }
    }

    private fun shot(name: String) {
        val dir = File(ins.targetContext.filesDir, "shots").apply { mkdirs() }
        ins.uiAutomation.takeScreenshot()?.let { b -> File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
}
