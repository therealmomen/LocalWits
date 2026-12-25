package com.localmind.app.agent

import com.localmind.engine.ToolCall
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Whether a question clearly asks for a fact of the world. The app then searches before the model begins: small models answer
 * such questions from memory although they are told not to, and deciding on the search would take them seconds.
 * What depends on the conversation or is about the user is left to the model, because the words alone would find nothing.
 */
internal fun asksForFact(question: String): Boolean {
    val text = plain(question)
    if (text.length !in 8..200 || needsNoSearch(question) || OF_THE_CONVERSATION.containsMatchIn(text) || OF_THE_PHONE.containsMatchIn(text) || SUM.containsMatchIn(text)) return false
    return ASKS.containsMatchIn(text) || CHANGES.containsMatchIn(text)
}

/** Greetings, feelings, stories and jokes. Small models search the web even for these. */
internal fun needsNoSearch(question: String): Boolean {
    val text = plain(question)
    return !SEARCH.containsMatchIn(text) && !CHANGES.containsMatchIn(text) && (SMALL_TALK.containsMatchIn(text) || GREETING.matches(text))
}

internal fun searchFor(question: String, count: Int) = ToolCall(
    id = "lookup", name = AppTools.WEB_SEARCH,
    arguments = buildJsonObject {
        put("query", JsonPrimitive(question.trim().replace(POLITE, "").trimEnd('?', '؟', '.', '!', ' ')))
        put("count", JsonPrimitive(count))
    }.toString(),
)

internal const val NO_SEARCH_NEEDED = "This needs no search. Answer the user yourself now."

private fun plain(text: String) = text.trim().lowercase().replace('’', '\'').replace(POLITE, "")

private val POLITE = Regex("^((hey|hi|hello|ok|okay|so|and|well|please|um|uh)\\b[, ]*)+|\\b(can|could|would) you (please )?tell me\\b|^(please )?tell me\\b|\\bdo you know\\b|\\bplease\\b", RegexOption.IGNORE_CASE)
private val ASKS = Regex("^[^\\p{L}]*(who|whose|when|where|which|what|what's|who's|how (many|much|tall|old|big|far|long|high|fast|large|heavy|deep))\\b|^[^\\p{L}]*(من هو|من هي|ما هو|ما هي|ما اسم|كم|متى|أين|اين|من فاز|مين)(\\s|$)")
private val CHANGES = Regex("\\b(latest|newest|news|price of|weather|president of|prime minister of|exchange rate|score of)\\b|أحدث|احدث|أخبار|اخبار|سعر|الطقس")
private val OF_THE_CONVERSATION = Regex("\\b(i|i'm|my|me|mine|we|us|our|you|your|it|its|he|his|she|her|they|their|them|there|this|that|these|those|one|ones)\\b|what's up|هناك|(^|\\s)(هو|هي|هذا|هذه|ذلك|أنت|انت|أنا|انا|عندي|لي)\\s*[؟?]?$|عمرك|اسمك|اسمي")
private val OF_THE_PHONE = Regex("\\b(alarms?|timers?|reminders?|calendar|meetings?|appointments?|battery (level|left|status)|the time|time is|the date|date is|day is|today's date|files?|documents?|notes|chats?|contacts?|apps?|tools?|settings?)\\b|الساعة|الساعه|التاريخ|اليوم\\s*[؟?]?$|منبه|بطاري|موعد|مواعيد")
private val SUM = Regex("\\d\\s*(plus|minus|times|divided|percent|[-+*/x×÷%])|(زائد|ناقص|ضرب|قسمة)")
private val SEARCH = Regex("\\b(search|look up|google|find)\\b|ابحث|بحث")
private val SMALL_TALK = Regex("\\b(story|stories|joke|jokes|poem|riddle|sing|how are you|how's it going|how do you feel|what do you think|do you like|do you prefer|i'm (a bit |so |very |really )?(tired|bored|sad|happy|fine|good|ok|okay|lonely|hungry)|i feel|good (morning|night|evening)|thank you|thanks|what's up|your name|who are you)\\b|نكتة|نكته|قصة|قصه|كيف حالك|كيفك|شكرا|مرحبا|السلام عليكم|صباح|مساء|ما رأيك|من أنت|من انت")
private val GREETING = Regex("[^\\p{L}]*((hi|hello|hey|yes|no|ok|okay|bye|cool|nice|great|wow|there)[^\\p{L}]*){0,4}")

internal const val SEARCHED_ALREADY = "You have searched already. Answer now from what you found, and say what you could not find."

/** What a search found, without the advice to go on searching. */
internal fun briefResult(text: String, limit: Int): String {
    val found = text.substringBefore("\n\nIf the answer is not here").substringBefore("\n\n[Searched with")
    val end = if (found.length <= limit) found.length else if (found[limit - 1].isHighSurrogate()) limit - 1 else limit
    return found.substring(0, end).trimEnd() + "\n\nAnswer now from this, in your own spoken words."
}
