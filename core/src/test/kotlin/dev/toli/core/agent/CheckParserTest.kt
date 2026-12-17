package dev.toli.core.agent

import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CheckParserTest {
    private val ui = """"ui":[{"id":"amount","kind":"number","purpose":"p"},{"id":"add","kind":"button","purpose":"p"},{"id":"total","kind":"text","purpose":"p"}]"""
    private val steps = """[{"t":"type","target":"amount","text":"900"},{"t":"tap","target":"add"},{"t":"expectNumber","target":"total","value":900}]"""
    private val want = listOf(Step.Type("amount", "900"), Step.Tap("add"), Step.ExpectNumber("total", 900.0))

    /** Each of these must give exactly [want] as the only check. */
    private val readable = mapOf(
        "clean" to """{$ui,"checks":[{"title":"T","why":"w","steps":$steps}]}""",
        "json fence" to "```json\n{$ui,\"checks\":[{\"title\":\"T\",\"steps\":$steps}]}\n```",
        "plain fence" to "```\n{$ui,\"checks\":[{\"steps\":$steps}]}\n```",
        "prose around it" to "Sure! Here are the checks {as asked}:\n{$ui,\"checks\":[{\"title\":\"T\",\"steps\":$steps}]}\nLet me know [if] you need more.",
        "thinking before it" to "<think>I need {amount} and [total].</think>{$ui,\"checks\":[{\"title\":\"T\",\"steps\":$steps}]}",
        "trailing commas" to """{$ui,"checks":[{"title":"T","steps":${steps.dropLast(1)},],},],}""",
        "comments" to "{$ui, // elements\n\"checks\":[/* one */{\"title\":\"T\",\"steps\":$steps}]}",
        "unquoted keys" to """{ui:[{id:amount},{id:add},{id:total}],checks:[{title:T,steps:[{t:type,target:amount,text:900},{t:tap,target:add},{t:expectNumber,target:total,value:900}]}]}""",
        "single quotes" to "{'ui':['amount','add','total'],'checks':[{'title':'T','steps':[{'t':'type','target':'amount','text':'900'},{'t':'tap','target':'add'},{'t':'expectNumber','target':'total','value':'900'}]}]}",
        "curly quotes" to "{$ui,\"checks\":[{\"title\":\"T\",\"steps\":$steps}]}".replace('"', '“'),
        "number as text with rupee sign" to "{$ui,\"checks\":[{\"title\":\"T\",\"steps\":${steps.replace("\"value\":900", "\"value\":\"₹ 900\"")}}]}",
        "number as a calculation" to "{$ui,\"checks\":[{\"title\":\"T\",\"steps\":${steps.replace("\"value\":900", "\"value\":\"(1000+800)/2\"")}}]}",
        "typed text as a number" to "{$ui,\"checks\":[{\"title\":\"T\",\"steps\":${steps.replace("\"900\"", "900")}}]}",
        "action key and other names" to """{$ui,"checks":[{"title":"T","steps":[{"action":"fill","target":"amount","value":"900"},{"action":"click","id":"add"},{"action":"expect_number","element":"total","equals":900}]}]}""",
        "type as the key" to """{$ui,"checks":[{"title":"T","steps":[{"type":"type","target":"amount","text":"900"},{"type":"tap","target":"add"},{"type":"expectNumber","target":"total","value":900}]}]}""",
        "kind as the key" to """{$ui,"checks":[{"title":"T","steps":[{"type":"amount","text":"900"},{"tap":"add"},{"expectNumber":"total","value":900}]}]}""",
        "ids in another style" to "{$ui,\"checks\":[{\"title\":\"T\",\"steps\":${steps.replace("\"amount\"", "\"#Amount\"").replace("\"total\"", "\"[data-testid='total']\"")}}]}",
        "ui as a map" to """{"ui":{"amount":"p","add":"p","total":"p"},"checks":[{"title":"T","steps":$steps}]}""",
        "no ui at all" to """{"checks":[{"title":"T","steps":$steps}]}""",
        "bare list of checks" to """[{"title":"T","steps":$steps}]""",
        "cut off in the second check" to """{$ui,"checks":[{"title":"T","steps":$steps},{"title":"U","steps":[{"t":"tap","tar""",
        "bad second check" to """{$ui,"checks":[{"title":"T","steps":$steps},{"title":"U","steps":[{"t":"tap","target":"nowhere"},{"t":"expectVisible","target":"total"}]}]}""",
        "check that is not an object" to """{$ui,"checks":[{"title":"T","steps":$steps},"and so on"]}""",
        "check without expectation" to """{$ui,"checks":[{"title":"T","steps":$steps},{"title":"U","steps":[{"t":"tap","target":"add"}]}]}""",
        "expectation on an unknown id" to "{$ui,\"checks\":[{\"title\":\"T\",\"steps\":${steps.dropLast(1)},{\"t\":\"expectVisible\",\"target\":\"ghost\"}]}]}",
        "upper case keys" to """{"UI":["amount","add","total"],"Checks":[{"Title":"T","Steps":$steps}]}""",
        "line break inside a text" to "{$ui,\"checks\":[{\"title\":\"T\",\"why\":\"a\nb\",\"steps\":$steps}]}",
    )

    @Test fun `every readable reply gives the same check`() {
        assertTrue(readable.size >= 20)
        for ((name, reply) in readable) {
            val read = readChecks(reply)
            assertEquals(listOf(want), read.checks.map { it.steps }, "$name: ${read.dropped}")
            assertEquals(setOf("amount", "add", "total"), read.ui.map { it.id }.toSet(), name)
        }
    }

    @Test fun `unusable replies give no checks and a reason`() {
        for (reply in listOf("", "I cannot do that.", "{", "[", "{]", "null", "42", "{\"checks\":[{\"steps\":[", "{\"checks\":7}", "{\"a\":{\"b\":1}}", "}{", "[".repeat(5_000), "{\"checks\":[[[]]]}")) {
            val read = readChecks(reply)
            assertEquals(0, read.checks.size, reply.take(40))
        }
        assertTrue(readChecks("no json").dropped.isNotEmpty())
    }

    @Test fun `bad steps are dropped with a reason and cannot smuggle anything in`() {
        val read = readChecks("""{$ui,"checks":[{"title":"T","steps":[
            {"t":"expectCount","target":"total","count":-4},{"t":"expectNumber","target":"total","value":"lots"},{"t":"expectText","target":"total","contains":" "},
            {"t":"wait","ms":99999999},{"t":"expectVisible","target":"total#0"},{"t":"expectVisible","target":"total#3"}]},
            {"title":"U","steps":[{"t":"eval","target":"total"},{"t":"expectVisible","target":"total"}]}]}""")
        assertEquals(listOf(listOf(Step.Wait(5_000), Step.ExpectVisible("total#3"))), read.checks.map { it.steps })
        assertEquals(listOf("Check 1, step 1", "Check 1, step 2", "Check 1, step 3", "Check 1, step 5", "Check 2, step 1"), read.dropped.filter { "step" in it }.map { it.substringBefore(":") })
    }

    @Test fun `known ids can be used without listing them again and old checks can be dropped`() {
        val read = readChecks("""{"ui":[],"drop":["c2"],"checks":[{"steps":[{"t":"reload"},{"t":"expectVisible","target":"total"}]}]}""", listOf(UiId("total", "text", "sum")))
        assertEquals(setOf("c2"), read.drop)
        assertEquals(listOf(Step.Reload, Step.ExpectVisible("total")), read.checks.single().steps)
        assertEquals("sum", read.ui.single().purpose)
    }

    @Test fun `the second opinion keeps, corrects or drops a number`() {
        val first = Step.ExpectNumber("total", 966.0)
        fun second(reply: String) = settle(first, assertNotNull(readAnswers(reply)[1]))
        assertEquals(966.0, second("""{"answers":[{"n":1,"calc":"840+840*15/100","value":1}]}"""), "the calculation counts")
        assertEquals(966.0, second("""{"answers":[{"n":1,"calc":"?","value":966}]}"""))
        assertEquals(966.0, second("""{"answers":[{"n":1,"calc":"?","value":"?"}]}"""), "no second opinion")
        assertEquals(856.8, second("""{"answers":[{"n":1,"calc":"840*1.02","value":856.8}]}""")!!, 1e-9)
        assertEquals(null, second("""{"answers":[{"n":1,"calc":"840*2","value":3}]}"""))
    }

    @Test fun `two second opinions, in words or with a sign, settle a number`() {
        val owes = Step.ExpectNumber("settlement-row", 15.0)
        fun both(a: String, b: String) = settle(owes, listOf(a, b).map { assertNotNull(readAnswers(it)[1]) })
        val words = """{"answers":[{"n":1,"calc":"?","value":"Ben owes Asha 30"}]}"""
        val minus = """{"answers":[{"n":1,"calc":"(90+30)/2-90","value":-30}]}"""
        assertEquals(30.0, both(words, minus), "words and a sign agree on 30")
        assertEquals(15.0, both(minus, """{"answers":[{"n":1,"calc":"30/2","value":15}]}"""), "one opinion that supports the first keeps it")
        assertEquals(null, both(minus, """{"answers":[{"n":1,"calc":"60","value":60}]}"""), "two opinions that disagree drop it")
        assertEquals(30.0, settle(owes, listOfNotNull(readAnswers(minus)[1], readAnswers("""{"answers":[]}""")[1]))!!, 1e-9, "one opinion alone still corrects")
        assertEquals(15.0, settle(owes, assertNotNull(readAnswers("""{"answers":[{"n":1,"value":"Ben owes Asha 40; Cleo owes Asha 30"}]}""")[1])), "two numbers in words are no opinion")
    }

    @Test fun `the steps decide the kind of an element`() {
        val read = readChecks("""{"ui":[{"id":"task-input","kind":"text","purpose":"a new task"},{"id":"when","kind":"text","purpose":"day"},{"id":"left","kind":"text","purpose":"tasks left"}],
            "checks":[{"title":"t","why":"w","steps":[{"t":"type","target":"task-input","text":"Milk"},{"t":"select","target":"when","value":"Monday"},{"t":"expectNumber","target":"left","value":1}]}]}""")
        assertEquals(listOf("input", "select", "text"), read.ui.map { it.kind })
    }

    @Test fun `an expected number is read exactly or not at all`() {
        mapOf("1530" to 1530.0, "240/16*102" to 1530.0, "₹ 1,530" to 1530.0, "Rs. 500" to 500.0, "900/3 = 300" to 300.0, "240/16 x 102" to 1530.0, "५००" to 500.0, "1,00,000" to 100000.0)
            .forEach { (text, value) -> assertEquals(value, expected(text)!!, 1e-9, text) }
        listOf("200*18%", "200+18%", "2 hours 30 minutes", "about 300", "").forEach { assertEquals(null, expected(it), it) }
    }
}
