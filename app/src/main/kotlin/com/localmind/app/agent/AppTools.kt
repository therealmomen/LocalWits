package com.localmind.app.agent

import kotlinx.coroutines.flow.first
import com.localmind.app.privacy.LOCAL_ONLY
import com.localmind.data.settings.SettingsRepository
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.provider.AlarmClock
import android.text.Html
import com.localmind.app.model.batteryCelsius
import com.localmind.app.model.memoryInfo
import com.localmind.mcp.exchange
import com.localmind.mcp.open
import com.localmind.mcp.readStart
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.DateTimeException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Tools that need nothing but the app. */
@Singleton
class AppTools @Inject constructor(@param:ApplicationContext private val context: Context, private val web: WebSearch, private val settings: SettingsRepository) {

    val all: List<AgentTool> = listOf(
        BuiltInTool(
            "get_time", "Date and time", "Get the current date, weekday and time.",
            parameters(Triple("time_zone?", "string", "For example Africa/Cairo. Without it, the zone of the phone.")), harmless = true,
        ) {
            val name = it.text("time_zone")
            val zone = try {
                if (name.isBlank()) ZoneId.systemDefault() else ZoneId.of(name)
            } catch (_: DateTimeException) {
                throw ToolException("There is no time zone \"$name\"")
            }
            ZonedDateTime.now(zone).format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm:ss", Locale.ENGLISH)) + " ($zone)"
        },
        BuiltInTool(
            "calculate", "Calculator", "Calculate an expression exactly. Use this for every calculation, also with times of day.",
            parameters(Triple("expression", "string", "For example (12.5 + 7) * 3^2 or sqrt(2) or 15% of 80 or 9:00 - 45 min - 1 h")), harmless = true,
        ) { calculated(it.text("expression")) },
        BuiltInTool("get_phone_status", "State of the phone", "Get how full the battery of this phone is right now, its temperature, free memory and storage, model and Android version. It knows nothing about other phones or what a phone is sold with.", harmless = true) { status() },
        BuiltInTool(
            WEB_SEARCH, "Web search", "Search the web. The first choice for every search, before search or research tools of servers. Use it for what is new, changes or is not certain: news, prices, products, people, exact facts. Answer from the results and name the address.",
            parameters(Triple("query", "string", "2 to 6 main words, not a whole sentence. For example: redmi note 15 battery capacity"), Triple("count?", "integer", "How many results, 1 to 10, normally 5")),
        ) { checkWeb(); web.search(it.text("query"), (it.number("count") ?: 5).coerceIn(1, 10).toInt()) },
        BuiltInTool(
            READ_PAGE, "Read a web page", "Get the text of a web page, for example when the results of a search do not say enough.",
            parameters(Triple("url", "string", "Address that begins with https://")),
        ) { checkWeb(); readPage(it.text("url")) },
        BuiltInTool("list_apps", "Installed apps", "List the apps on this phone with the names of their packages.", parameters(Triple("search?", "string", "Only apps with this in their name"))) {
            val wanted = it.text("search")
            val apps = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { app -> app.loadLabel(context.packageManager).toString() to app.activityInfo.packageName }
                .filter { (label, name) -> label.contains(wanted, ignoreCase = true) || name.contains(wanted, ignoreCase = true) }
                .distinct().sortedBy { (label, _) -> label.lowercase() }
            if (apps.isEmpty()) "No app matches \"$wanted\"" else apps.joinToString("\n") { (label, name) -> "$label: $name" }
        },
        BuiltInTool("open_app", "Open an app", "Open an app on this phone.", parameters(Triple("package", "string", "Name of the package, from list_apps"))) {
            val name = it.text("package")
            show(context.packageManager.getLaunchIntentForPackage(name) ?: throw ToolException("There is no app \"$name\". Use list_apps to find it."), "Opened $name")
        },
        BuiltInTool("open_link", "Open a link", "Open a web address, or another link such as geo: or tel:, in the app that is made for it.", parameters(Triple("url", "string", ""))) {
            val uri = Uri.parse(it.text("url"))
            if (uri.scheme !in setOf("https", "http", "geo", "tel", "mailto", "sms", "market")) throw ToolException("Links of the kind \"${uri.scheme}\" cannot be opened")
            if (uri.scheme !in setOf("geo", "tel", "sms")) checkWeb()
            show(Intent(if (uri.scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW, uri), "Opened $uri")
        },
        BuiltInTool(
            "set_alarm", "Set an alarm", "Set an alarm in the clock app at a time of day, today or tomorrow. You need no date for it. Work out the time first when the user only says what it is for.",
            parameters(Triple("hour", "integer", "0 to 23"), Triple("minute", "integer", "0 to 59"), Triple("label?", "string", "")), once = true,
        ) {
            val (hour, minute) = (it.number("hour") ?: -1) to (it.number("minute") ?: -1)
            if (hour !in 0..23 || minute !in 0..59) throw ToolException("The hour has to be 0 to 23 and the minute 0 to 59. For something in some minutes or hours from now, call set_timer instead.")
            show(
                Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour.toInt()).putExtra(AlarmClock.EXTRA_MINUTES, minute.toInt())
                    .putExtra(AlarmClock.EXTRA_MESSAGE, it.text("label")).putExtra(AlarmClock.EXTRA_SKIP_UI, true),
                "Asked the clock app for an alarm at %02d:%02d".format(Locale.ROOT, hour, minute),
            )
        },
        BuiltInTool(
            "set_timer", "Set a timer", "Start a timer in the clock app. Also for a reminder in some minutes or hours, with what to remember as the label.",
            parameters(Triple("hours?", "integer", ""), Triple("minutes?", "integer", ""), Triple("seconds?", "integer", ""), Triple("label?", "string", "")), once = true,
        ) {
            val seconds = timerSeconds(it)
            if (seconds !in 1..86_400) throw ToolException("Say how long, for example {\"minutes\": 10}. The most is 24 hours.")
            show(
                Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, it.text("label")).putExtra(AlarmClock.EXTRA_SKIP_UI, true),
                "Asked the clock app for a timer of ${inWords(seconds)}",
            )
        },
        BuiltInTool("copy_text", "Copy text", "Put a text on the clipboard, for the user to paste.", parameters(Triple("text", "string", "")), once = true) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LocalWits", it.text("text")))
            "Copied"
        },
    )

    /** Other apps can only be opened while the user looks at this one; Android would silently ignore it otherwise. */
    internal suspend fun show(intent: Intent, done: String): String = withContext(Dispatchers.Main) {
        if (!isOnScreen()) {
            throw ToolException("LocalWits is not on the screen, so Android does not let it open anything")
        }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            done
        } catch (_: ActivityNotFoundException) {
            throw ToolException("There is no app for this on the phone")
        } catch (e: SecurityException) {
            throw ToolException("Android does not allow this: ${e.message}")
        }
    }

    private fun status(): String {
        val battery = context.getSystemService(BatteryManager::class.java)
        val memory = memoryInfo(context)
        val storage = StatFs(context.filesDir.path)
        fun gb(bytes: Long) = "%.1f GB".format(Locale.ROOT, bytes / 1e9)
        return """
            Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}
            The battery is ${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} percent full and ${if (battery.isCharging) "is charging" else "is not charging"}.
            Its temperature is ${batteryCelsius(context)} °C.
            Its capacity in mAh is not known here. The web knows it.
            Memory: ${gb(memory.availMem)} free of ${gb(memory.totalMem)}
            Storage: ${gb(storage.availableBytes)} free of ${gb(storage.totalBytes)}
        """.trimIndent()
    }

    /** The switch may be turned on in the middle of a reply. */
    private suspend fun checkWeb() {
        if (settings.options.first().privacy.localOnly) throw ToolException(LOCAL_ONLY)
    }

    private suspend fun readPage(address: String): String {
        val url = if ("://" in address) address else "https://$address"
        if (Uri.parse(url).scheme !in setOf("http", "https")) throw ToolException("Only http and https addresses work")
        return try {
            open(url, "GET", mapOf("Accept" to "text/html,text/plain,application/json;q=0.9", "User-Agent" to "Mozilla/5.0 (Android) LocalWits"), 30_000).exchange(null) { http ->
                val type = http.contentType.orEmpty().lowercase()
                if (type.isNotEmpty() && listOf("text/", "json", "xml").none { it in type }) throw ToolException("This address leads to a file ($type), not to a page")
                val text = http.inputStream.use { it.readStart(MAX_PAGE_BYTES).decodeToString() }
                if ("html" in type || text.trimStart().startsWith("<")) pageText(text) else text
            }
        } catch (e: IOException) {
            throw ToolException("The page cannot be read: ${e.message}")
        }.ifBlank { "The page has no text. It may need JavaScript." }
    }

    companion object {
        const val WEB_SEARCH = "web_search"
        const val READ_PAGE = "read_web_page"

        private const val MAX_PAGE_BYTES = 1_500_000
    }
}

/** Whether the user is looking at the app. */
internal fun isOnScreen(): Boolean {
    val process = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
    return process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}

internal fun plainText(html: String) = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString().trim()

/** The readable part of a web page. */
internal fun pageText(html: String): String {
    val options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    fun String.without(tag: String) = replace(Regex("<$tag\\b.*?</$tag\\s*>", options), " ")
    val title = Regex("<title[^>]*>(.*?)</title", options).find(html)?.groupValues?.get(1)?.let(::plainText).orEmpty()
    val body = listOf("script", "style", "noscript", "svg", "head", "nav", "footer", "form", "template").fold(html) { rest, tag -> rest.without(tag) }
        .replace(Regex("<!--.*?-->", options), " ")
    val text = plainText(body).replace('\uFFFC', ' ').replace(Regex("[ \\t\\u00A0]+"), " ").replace(Regex(" ?\\n\\s*"), "\n")
    return listOf(title, text).filter { it.isNotBlank() }.joinToString("\n\n")
}

/** Models are bad at turning minutes into seconds, so they do not have to. */
internal fun timerSeconds(arguments: JsonObject): Int =
    listOf("hours" to 3_600, "minutes" to 60, "seconds" to 1).sumOf { (name, factor) -> (arguments.number(name)?.toDouble() ?: 0.0).coerceIn(0.0, 100_000.0) * factor }.toInt()

internal fun inWords(seconds: Int): String =
    listOf(seconds / 3_600 to "hour", seconds / 60 % 60 to "minute", seconds % 60 to "second").filter { it.first > 0 }.joinToString(" and ") { (count, unit) -> "$count $unit" + if (count == 1) "" else "s" }
