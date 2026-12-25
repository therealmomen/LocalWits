package com.localmind.app.agent

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** The result in words. "18 % 200" is a remainder for a computer, but often meant as a percentage, so both are told. */
internal fun calculated(expression: String): String {
    if (CLOCK.containsMatchIn(expression)) return clockTime(expression)
    val result = plainNumber(calculate(expression))
    val (part, whole) = Regex("^\\s*([0-9.]+)\\s*%\\s*([0-9.]+)\\s*$").find(expression)?.destructured ?: return result
    return "$result is the remainder of $part divided by $whole. But $part percent of $whole is ${plainNumber(calculate("$part/100*$whole"))}."
}

private val CLOCK = Regex("(?<![\\d:.])(\\d{1,2}):(\\d{2})(?::\\d{2})?\\s*([ap]m)?", RegexOption.IGNORE_CASE)
private val DURATION = Regex("(\\d+(?:\\.\\d+)?)\\s*(hours?|hrs?|h|minutes?|mins?|min|m)\\b", RegexOption.IGNORE_CASE)

/** "9:00 - 45 minutes - 30 minutes" is 07:45, and "17:30 - 9:15" is 8 hours and 15 minutes. */
private fun clockTime(expression: String): String {
    val lengths = DURATION.replace(CLOCK.replace(expression) { "<${it.value}>" }) { found ->
        val (number, unit) = found.destructured
        "(" + plainNumber(number.toDouble() * if (unit.lowercase().startsWith("h")) 60 else 1) + ")"
    }
    fun value(time: (MatchResult) -> Int) = calculate(Regex("<([^>]*)>").replace(lengths) { "(${time(CLOCK.find(it.groupValues[1])!!)})" })
    val minutes = value { found ->
        val (hour, minute, half) = found.destructured
        if (hour.toInt() > 24 || minute.toInt() > 59) throw ToolException("${found.value} is not a time")
        val hours = when (half.lowercase()) { "pm" -> hour.toInt() % 12 + 12; "am" -> hour.toInt() % 12; else -> hour.toInt() }
        hours * 60 + minute.toInt()
    }.let { Math.round(it) }
    // One time more is added than taken away: the result is a time. As many of both: it is the length between them.
    return when (Math.round(value { 1 } - value { 0 })) {
        0L -> "${if (minutes < 0) "-" else ""}${inWords((abs(minutes) * 60).toInt())}"
        1L -> "%02d:%02d".format(java.util.Locale.ROOT, Math.floorMod(minutes, 1440L) / 60, Math.floorMod(minutes, 60L)) + when (Math.floorDiv(minutes, 1440L)) {
            0L -> ""
            -1L -> " on the day before"
            1L -> " on the next day"
            else -> ", ${abs(Math.floorDiv(minutes, 1440L))} days ${if (minutes < 0) "before" else "later"}"
        }
        else -> throw ToolException("Times cannot be added to each other. For example: 9:00 - 45 min - 30 min")
    }
}

/** Works out an expression such as `2 * (3 + 4)^2`. */
internal fun calculate(expression: String): Double = Calculator(expression).result()

private class Calculator(text: String) {
    // "18.5% of 2,450"
    private val text = text.replace(Regex("(?i)%\\s*(of|من)\\b"), "/100*").replace(Regex("(?<=\\d),(?=\\d{3}(\\D|$))"), "").replace("**", "^").replace('×', '*').replace('·', '*').replace('÷', '/').replace('−', '-').filterNot { it.isWhitespace() }
    private val splitNumber = Regex("[0-9.]\\s+[0-9.]").containsMatchIn(text)
    private var at = 0

    fun result(): Double {
        if (splitNumber) throw ToolException("There is a sign missing between two numbers")
        val value = sum()
        if (at < text.length) wrong()
        if (value.isNaN() || value.isInfinite()) throw ToolException("This has no result, for example because of a division by zero")
        return value
    }

    private fun sum(): Double {
        var value = product()
        while (true) value = if (take('+')) value + product() else if (take('-')) value - product() else return value
    }

    private fun product(): Double {
        var value = signed()
        while (true) {
            value = if (take('*')) value * signed() else if (take('/')) value / signed() else if (take('%')) {
                // "50%" at the end of a number, or the remainder of "7 % 3".
                if (at == text.length || text[at] in "+-*/)") value / 100 else value % signed()
            } else return value
        }
    }

    private fun signed(): Double = if (take('-')) -signed() else if (take('+')) signed() else power()

    private fun power(): Double {
        val base = single()
        return if (take('^')) base.pow(signed()) else base
    }

    private fun single(): Double {
        if (take('(')) return sum().also { if (!take(')')) wrong() }
        val start = at
        while (at < text.length && (text[at].isDigit() || text[at] == '.')) at++
        // An exponent such as 1e6.
        if (at > start && at < text.length && text[at] in "eE") {
            val next = text.getOrNull(at + 1)
            if (next != null && (next.isDigit() || next in "+-" && text.getOrNull(at + 2)?.isDigit() == true)) {
                at += 2
                while (at < text.length && text[at].isDigit()) at++
            }
        }
        if (at > start) return text.substring(start, at).toDoubleOrNull() ?: wrong()
        while (at < text.length && (text[at].isLetter() || at > start && text[at].isDigit())) at++
        val name = text.substring(start, at).lowercase()
        when (name) {
            "pi", "π" -> return Math.PI
            "e" -> return Math.E
        }
        val function = FUNCTIONS[name] ?: wrong()
        if (!take('(')) wrong()
        return function(sum()).also { if (!take(')')) wrong() }
    }

    private fun take(c: Char): Boolean = (text.getOrNull(at) == c).also { if (it) at++ }

    private fun wrong(): Nothing = throw ToolException(
        "\"$text\" cannot be calculated (problem at position ${at + 1}). Use numbers, + - * / % ^, brackets and ${FUNCTIONS.keys.joinToString()}",
    )

    private companion object {
        val FUNCTIONS = mapOf<String, (Double) -> Double>(
            "sqrt" to ::sqrt, "abs" to { x -> abs(x) }, "sin" to ::sin, "cos" to ::cos, "tan" to ::tan, "ln" to ::ln, "log" to ::log10,
            "exp" to ::exp, "round" to ::round, "floor" to ::floor, "ceil" to ::ceil,
        )
    }
}

/** Without a needless ".0" or the last digits that floating-point numbers get wrong. */
internal fun plainNumber(value: Double): String =
    java.math.BigDecimal(value).round(java.math.MathContext(14)).stripTrailingZeros().toPlainString()
