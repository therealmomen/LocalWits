package com.localmind.app.agent

import com.localmind.app.files.CREATE_FILE
import com.localmind.engine.ToolSpec

const val MORE_TOOLS = "more_tools"

/**
 * Which tools a model is told about. A small model picks better from few tools, and reading about all of them takes seconds before
 * its first word. So it gets the ones that fit what the user has written, and [MORE_TOOLS], which names the others.
 *
 * What fits is judged by all messages of the user, so within a chat the tools only become more. Otherwise the engine would have to
 * read everything again.
 */
internal class ToolChoice(all: Map<String, AgentTool>, conversation: String, private val room: Int, used: Set<String> = emptySet(), choose: Boolean = true, private val spoken: Boolean = false) {
    private val conversation = conversation.lowercase()
    private val shown: MutableSet<String> = if (choose || spoken) ((if (spoken) fittingSpoken(all, conversation) else fitting(all, conversation)) + used.filter { it in all }).toMutableSet() else all.keys.toMutableSet()

    private val more: AgentTool? = (all.keys - shown).takeIf { it.size >= LEAST_HIDDEN }?.let { hidden ->
        BuiltInTool(
            MORE_TOOLS, "More tools", if (spoken) SPOKEN_MORE else "Get more tools, when none of yours fits. There are also: ${hidden.joinToString(limit = MOST_NAMED)}",
            parameters(Triple("names", "string", if (spoken) "What you want to do" else "Names of the tools that you need")), harmless = true,
        ) { arguments ->
            val words = arguments.values.joinToString(" ").lowercase()
            val found = all.filterKeys { it !in shown && it.lowercase() in words }.ifEmpty { all.filterKeys { it !in shown && it in fitting(all, words) } }
            if (found.isEmpty()) throw ToolException("There is no such tool. The others are: ${(all.keys - shown).joinToString()}")
            shown += found.keys
            "You can call these now:\n" + found.entries.joinToString("\n") { (name, tool) -> "$name: ${tool.spec.description}" }
        }
    }

    /** Everything that can be called, also what the model was not told about. */
    val tools: Map<String, AgentTool> = if (more == null) all else all + (more.key to more)

    init {
        if (more == null) shown += all.keys
    }

    /** What the model is told. It grows when the model asks for more. */
    fun specs(): List<ToolSpec> = fitTools(tools.filterKeys { it in shown || it == MORE_TOOLS }, conversation, room)

    /** A tool that was called without being shown stays, so that the next call is a better one. */
    fun called(name: String) {
        if (name !in tools || name == MORE_TOOLS) return
        shown += name
        COMPANIONS[name]?.let { shown += it.filter { companion -> companion in tools } }
    }

    private companion object {
        /** Hiding fewer is not worth a tool of its own. */
        const val LEAST_HIDDEN = 4
        const val MOST_NAMED = 40

        /** What follows after a tool. */
        val COMPANIONS = mapOf("load_skill" to setOf("run_js", "run_intent"), "list_apps" to setOf("open_app"), "read_screen" to setOf("tap_screen", "swipe_screen", "type_text", "press_key"))
    }
}

/** Useful for most questions. */
private val ALWAYS = setOf("calculate", "get_time", AppTools.WEB_SEARCH, AppTools.READ_PAGE, "load_skill", "search_document", "transcribe")

/** The words of the user that a tool is for, in English and Arabic. */
private val TOPICS: List<Pair<Regex, Set<String>>> = listOf(
    "\\bpdf\\b|\\bword\\b|docx?\\b|xlsx?\\b|excel|spreadsheet|pptx?\\b|power ?point|presentations?\\b|\\bslides?\\b|\\bcsv\\b|\\bfiles?\\b|documents?\\b|\\b(make|create|write|export|save)\\b.*\\b(table|sheet|report|letter|invoice|list|cv|resume)\\b|ملف|مستند|جدول|تقرير|عرض تقديمي|شرائح|بوربوينت|باوربوينت|وورد|اكسل|إكسل" to setOf(CREATE_FILE),
    "remind|don't let me forget|ذك(ر|ّر)ني|تذكير" to setOf("set_reminder", "list_reminders", "cancel_reminder"),
    "calendar|appointment|meeting|\\bevents?\\b|schedule|\\bbusy\\b|\\bfree\\b|\\bplans?\\b|\\bday\\b|\\bweek\\b|تقويم|موعد|مواعيد|اجتماع|مشغول" to setOf("read_calendar", "add_event"),
    "\\bcall\\b|\\bphone\\b|\\bnumber\\b|contacts?\\b|\\bsms\\b|\\btext\\b|message|e-?mail|\\b(tell|ask|write|invite) [a-z]+\\b|اتصل|رقم|جهات|رسالة|رساله|[اأ]رسل|كلم" to setOf("find_contact", "make_call", "send_sms"),
    "alarm|timer|wake|remind|countdown|o'clock|\\b\\d{1,2} ?(am|pm|min|sec|hour)|\\d:\\d\\d|منبه|مؤقت|تايمر|صح(ي|ين)ي|ذك(ر|ّر)ني|دقيق|دقائق|الساعة|الساعه" to setOf("set_alarm", "set_timer"),
    "\\bapps?\\b|\\bopen|launch|\\bstart\\b|\\brun\\b|تطبيق|برنامج|افتح|إفتح|شغ(ل|ّل)" to setOf("list_apps", "open_app"),
    "\\blinks?\\b|https?:|website|\\bsite\\b|\\bopen\\b|\\bmaps?\\b|navigate|directions|\\bcall\\b|\\bdial|رابط|موقع|خريطة|اتصل" to setOf("open_link"),
    "\\bcopy|clipboard|\\bpaste|انسخ|نسخ|الحافظة" to setOf("copy_text"),
    "battery|charg|storage|memory|\\bram\\b|free space|temperature|\\bhot\\b|(my|this|the) (phone|device)|android version|بطاري|شحن|مساحة|الذاكرة|حرارة|هاتفي|جوالي|موبايل|تلفون" to setOf("get_phone_status"),
    "remember|forget|\\b(i|i'm|i’m|my|me|we|our)\\b|تذكر|تذك(ر|ّر)|انس|إنس|اسمي|\\bأنا\\b|\\bانا\\b|أحب|احب|عندي|حساسية" to setOf("remember", "forget"),
    "\\b(my|our) (notes?|documents?|files?|chats?|trips?|plans?|\\w+ (notes?|documents?|files?|chats?|trips?))|did (i|we)|\\bi (wrote|said|told|asked|saved|noted)|we (talked|said|discussed)|earlier|last time|previous|documents?|\\bfiles?\\b|\\bnotes?\\b|\\bchats?\\b|كتبت|قلت|ملف|مستند|ملاحظ|محادث|سابق" to setOf(SEARCH_MY_DATA),
    "\\bevery\\b|\\beach (day|morning|evening|week|hour)|daily|weekly|hourly|background|\\bgoal|schedule|remind|later|\\bكل\\b|يومي|أسبوع|اسبوع|هدف|لاحق" to setOf("start_goal"),
    "\\bagents?\\b|compare|research|parallel|several|\\beach of\\b|قارن|وكلاء" to setOf("run_agents"),
    "research|\\breport on\\b|in depth|thorough|\\bsources\\b|ابحث|بحث" to setOf("research"),
    "e-?mail|\\bmail\\b|\\bsms\\b|\\btext (to|my|him|her|them)|message|\\bsend\\b|رسالة|رساله|ايميل|إيميل|بريد|[اأ]رسل" to setOf("run_intent"),
    "localwits|this app|\\berror|crash|not work|doesn't work|broken|خطأ|مشكلة" to setOf(TROUBLESHOOT),
    "\\bmap\\b|\\bhash|wikipedia|\\bscript|count (the )?(words|letters|characters)|adventure|\\bgame\\b|خريطة|ويكيبيديا" to setOf("run_js"),
    "\\btap\\b|swipe|scroll|\\bscreen|settings?|wi-?fi|bluetooth|brightness|volume|install|uninstall|permission|\\bshell|command|\\badb\\b|\\btype\\b|\\bpress\\b|شاشة|الشاشه|إعداد|اعداد|واي|بلوتوث|سطوع|صوت|ثبت|صلاحي" to
        setOf("run_shell", "read_screen", "tap_screen", "swipe_screen", "type_text", "press_key", "stop_app", "install_app", "uninstall_app", "change_setting", "change_permission"),
).map { (words, tools) -> Regex(words) to tools }

private val ALARM = Regex("alarm|timer|wake|countdown|منبه|مؤقت|تايمر|صح(ي|ين)ي")
private val OTHER_DEVICE = Regex("\\b(iphone|ipad|galaxy|pixel|redmi|xiaomi|poco|oneplus|samsung|huawei|honor|oppo|vivo|realme|nokia|motorola|macbook|thinkpad)\\b|ايفون|آيفون|سامسونج|شاومي|ريدمي")
private val OWN_DEVICE = Regex("\\b(my|mine|this)\\b|هاتفي|جوالي|موبايلي|بطاريتي|تلفوني|هذا")

private val KNOWN = TOPICS.flatMap { it.second }.toSet() + ALWAYS

/** Whether the words above can judge this text. In other languages, every tool is shown instead of leaving out the right one. */
private fun isReadable(text: String): Boolean {
    val words = Regex("[\\p{L}']+").findAll(text).map { it.value }.toList()
    if (words.isEmpty()) return false
    val known = words.count { it in COMMON || it.any { c -> c in '\u0600'..'\u06FF' } }
    return known * 6 >= words.size
}

private val COMMON = ("the a an is are was be to of and in on at for with it this that what who how when where which why do does did can could will would i you he she we they my your me " +
    "please tell show give set open find search write make get hi hello hey thanks yes no not from about up out all some any today tomorrow every if so then").split(' ').toSet()

internal fun fitting(all: Map<String, AgentTool>, conversation: String): Set<String> {
    val text = conversation.lowercase()
    if (text.isNotBlank() && !isReadable(text)) return all.keys
    val wanted = (ALWAYS + TOPICS.filter { (words, _) -> words.containsMatchIn(text) }.flatMap { it.second })
        // "How large is the battery of the Galaxy S26" is not about this phone.
        .let { if (OTHER_DEVICE.containsMatchIn(text) && !OWN_DEVICE.containsMatchIn(text)) it - "get_phone_status" else it }
        // "Remind me at 20:07" became a timer of 20 hours.
        .let { if ("set_reminder" in all && "set_reminder" in it && !ALARM.containsMatchIn(text)) it - "set_alarm" - "set_timer" else it }
    val words = Regex("[\\p{L}\\p{N}]{4,}").findAll(text).map { it.value }.toSet()
    val hasSearch = AppTools.WEB_SEARCH in all
    val remote = all.entries.filter { '/' in it.value.key && !(hasSearch && it.value.stepsBack) }
    return all.filter { (name, tool) ->
        when {
            name in wanted || name in text -> true
            hasSearch && tool.stepsBack -> isNamed(tool, text)
            tool.key.startsWith("code/") -> true
            // Few tools of the user's own servers do no harm. Of many, those are shown that the conversation is about.
            '/' in tool.key -> remote.size <= FEW || isAbout(tool, text, words)
            else -> name !in KNOWN
        }
    }.keys
}

/** "Search with Tavily", or a word for what only this tool can do, such as research. */
private fun isNamed(tool: AgentTool, text: String): Boolean {
    val server = tool.title.substringBefore(": ", "").lowercase()
    return server.isNotEmpty() && server in text || listOf("research", "crawl").any { it in tool.spec.name.lowercase() && it in text }
}

private fun isAbout(tool: AgentTool, text: String, words: Set<String>): Boolean {
    val server = tool.title.substringBefore(": ", "").lowercase()
    val about = "${tool.spec.name} ${tool.title} ${tool.spec.description}".lowercase()
    return server.isNotEmpty() && server in text || words.any { it !in COMMON && it in about }
}

private const val FEW = 10

/**
 * While somebody waits for a spoken answer, each tool costs time. These few are read before the question is known, so they are always
 * the same. Only when the question clearly is about something else, its tools come along, and everything is read again.
 */
internal fun fittingSpoken(all: Map<String, AgentTool>, conversation: String): Set<String> {
    // "Tell me a story" is no message to somebody.
    val text = conversation.lowercase().replace(ABOUT_ME, " ")
    val wanted = TOPICS.filter { (words, _) -> words.containsMatchIn(text) }.flatMap { it.second }.toSet()
        // "I" and "my" are in almost every sentence.
        .let { if (EXPLICIT_MEMORY.containsMatchIn(text)) it else it - "remember" - "forget" }
        .let { if ("set_reminder" in all && "set_reminder" in it && !ALARM.containsMatchIn(text)) it - "set_alarm" - "set_timer" else it }
    return all.filter { (name, tool) -> name in SPOKEN_ALWAYS || name in wanted && '/' !in tool.key || '/' in tool.key && isNamed(tool, text) }.keys
}

private val ABOUT_ME = Regex("\\b(tell|ask|write|show|give) (me|us)\\b")
private val SPOKEN_ALWAYS = setOf("get_time", AppTools.WEB_SEARCH)
private val EXPLICIT_MEMORY = Regex("remember|forget|تذكر|تذك(ر|ّر)|\\bانس|إنس")
private const val SPOKEN_MORE = "Get more tools, for anything on this phone, in files or on web pages. Say what you want to do."
