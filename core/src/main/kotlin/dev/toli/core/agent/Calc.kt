package dev.toli.core.agent

/** Works out "840+840*15/100". Null for anything that is not plain arithmetic. Small models set up a sum better than they solve it. */
fun calculate(expression: String): Double? {
    val s = expression.replace('×', '*').replace('÷', '/').replace('−', '-').replace(Regex("""(?<=\d),(?=\d)"""), "").filterNot { it.isWhitespace() || it == '₹' }
    if (s.isEmpty() || s.length > 200) return null
    var at = 0
    var depth = 0
    fun eat(c: Char) = (at < s.length && s[at] == c).also { if (it) at++ }
    lateinit var sum: () -> Double?
    fun atom(): Double? = when {
        ++depth > 100 -> null
        eat('-') -> atom()?.let { -it }
        eat('(') -> sum().takeIf { eat(')') }
        else -> {
            val from = at
            while (at < s.length && (s[at].isDigit() || s[at] == '.')) at++
            s.substring(from, at).toDoubleOrNull()
        }
    }
    fun product(): Double? {
        var value = atom() ?: return null
        while (true) value = if (eat('*')) value * (atom() ?: return null) else if (eat('/')) value / (atom() ?: return null) else return value
    }
    sum = fun(): Double? {
        var value = product() ?: return null
        while (true) value = if (eat('+')) value + (product() ?: return null) else if (eat('-')) value - (product() ?: return null) else return value
    }
    return sum()?.takeIf { at == s.length && it.isFinite() }
}
