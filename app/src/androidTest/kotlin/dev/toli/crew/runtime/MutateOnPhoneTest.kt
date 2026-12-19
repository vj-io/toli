package dev.toli.crew.runtime

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.Step
import dev.toli.core.job.Step.*
import dev.toli.core.prove.CLICK
import dev.toli.core.prove.FILTER
import dev.toli.core.prove.SAVE
import dev.toli.core.prove.Strength
import dev.toli.core.prove.mutants
import dev.toli.core.prove.prove
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Deliberate breakages in a real WebView: every copy must open cleanly (so the changes are valid JavaScript), weak checks must
 * let the planted breakages through, and strong checks must catch them. This is the positive control for the card's line.
 */
@RunWith(AndroidJUnit4::class)
class MutateOnPhoneTest {
    private lateinit var screen: ActivityScenario<RunActivity>
    private lateinit var driver: WebAppDriver

    @Before fun open() {
        screen = launchRun("test-host", "Host", page(""))
        screen.onActivity { driver = WebAppDriver(it); it.setContentView(driver.view) }
    }

    @After fun shut() { runBlocking { driver.close() }; screen.close() }

    private fun check(id: String, vararg steps: Step) = Check(id, id, steps = steps.toList())
    private fun strength(app: AppBundle, vararg checks: Check): Strength = runBlocking {
        val proof = driver.prove(app, checks.toList(), "n", "Phone", app.hash, { "h" }) { _, _ -> }
        assertTrue("the real app passes: ${proof.results}", proof.pass)
        proof.strength!!.also { note("${checks.map { it.id }}: $it") }
    }

    /** A list with a search. Saves, filters and listens for taps: three breakages. */
    private val search = page(
        "<input data-testid=\"name\"><button data-testid=\"add\">Add</button><input data-testid=\"q\"><ul data-testid=\"list\"></ul><script src=\"app.js\"></script>",
        "app.js" to """
            const ${'$'} = (id) => document.querySelector(`[data-testid="${'$'}{id}"]`);
            let items = JSON.parse(localStorage.getItem('items') || '[]');
            function draw() {
              const q = ${'$'}('q').value.toLowerCase();
              ${'$'}('list').replaceChildren(...items.filter((n) => n.toLowerCase().includes(q)).map((n) => {
                const li = document.createElement('li'); li.dataset.testid = 'item'; li.textContent = n; return li;
              }));
            }
            ${'$'}('add').addEventListener('click', () => { items.push(${'$'}('name').value); localStorage.setItem('items', JSON.stringify(items)); ${'$'}('name').value = ''; draw(); });
            ${'$'}('q').addEventListener('input', draw);
            draw();
        """.trimIndent(),
    )

    @Test fun aOneRowSearchWithoutReloadMissesSavingAndFiltering() {
        assertEquals(listOf(SAVE, FILTER, CLICK), mutants(search).map { it.kind })
        val s = strength(search, check("search", Type("name", "Asha"), Tap("add"), Type("q", "As"), ExpectCount("item", 1)))
        assertEquals(Strength(tried = 3, caught = 1, missed = listOf(SAVE, FILTER)), s)
    }

    @Test fun aTwoRowSearchAndAReloadCatchEverything() {
        val s = strength(
            search,
            check("search", Type("name", "Asha"), Tap("add"), Type("name", "Bilal"), Tap("add"), Type("q", "As"), ExpectCount("item", 1)),
            check("saved", Type("name", "Asha"), Tap("add"), Reload, ExpectCount("item", 1)),
        )
        assertEquals(Strength(tried = 3, caught = 3), s)
    }

    @Test fun theSplitterWithoutReloadOrToggleMissesSavingAndTheToggle() {
        val app = fixture("splitter")
        val weak = strength(app, check("total", Type("what", "Tea"), Type("amount", "30"), Tap("add"), ExpectNumber("total", 30.0)))
        assertEquals(mutants(app).size, weak.tried) // every copy opened without an error
        assertEquals(listOf(SAVE, CLICK), weak.missed)
        val strong = strength(
            app,
            check("total", Type("what", "Tea"), Type("amount", "30"), Tap("add"), ExpectNumber("total", 30.0), ExpectNumber("share", 10.0)),
            check("saved", Type("amount", "30"), Tap("add"), Reload, ExpectCount("item", 1)),
            check("details", ExpectHidden("details"), Tap("details-toggle"), ExpectVisible("details")),
        )
        assertEquals(Strength(tried = mutants(app).size, caught = mutants(app).size), strong)
    }
}
