package com.localmind.app.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.telephony.SmsManager
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.localmind.app.R
import com.localmind.app.assist.Reminders
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Things of the user that a model may only use after they have switched each one on, here and in Android. */
enum class Personal(@param:StringRes val title: Int, @param:StringRes val body: Int, val permissions: List<String>) {
    REMINDERS(R.string.reminders, R.string.personal_reminders, if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()),
    CALENDAR(R.string.personal_calendar, R.string.personal_calendar_body, listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)),
    CONTACTS(R.string.personal_contacts, R.string.personal_contacts_body, listOf(Manifest.permission.READ_CONTACTS)),
    CALLS(R.string.personal_calls, R.string.personal_calls_body, listOf(Manifest.permission.CALL_PHONE)),
    MESSAGES(R.string.personal_messages, R.string.personal_messages_body, listOf(Manifest.permission.SEND_SMS)),
    ;

    fun isAllowed(context: Context) = permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
}

/** Takes the place of [tool] and does nothing, so nobody has to be asked. */
internal class SwitchedOff(private val tool: AgentTool, private val area: String, private val place: String) : AgentTool {
    override val key = tool.key
    override val spec = tool.spec
    override val title = tool.title
    override val harmless = true

    override suspend fun run(arguments: JsonObject): ToolOutput =
        throw ToolException("The user has not switched on \"$area\" for you. Do not try it again. Tell the user that they can switch on \"$area\" in LocalWits, under $place, and then ask you again.")
}

/** The everyday tools of an assistant. */
@Singleton
class PersonalTools @Inject constructor(@param:ApplicationContext private val context: Context, private val reminders: Reminders, private val app: AppTools) {
    /** Those that the user and Android allow. The others only say where to switch them on, as the user cannot know why the model will not help. */
    fun tools(on: Set<String>): List<AgentTool> = Personal.entries.flatMap { area ->
        val tools = byArea.getValue(area)
        if (area.name in on && area.isAllowed(context)) tools else tools.map { SwitchedOff(it, context.getString(area.title), "${context.getString(R.string.tab_agents)} > ${context.getString(R.string.assistant)} > ${context.getString(R.string.personal)}") }
    }

    private val byArea: Map<Personal, List<AgentTool>> = mapOf(
        Personal.REMINDERS to listOf(
            BuiltInTool(
                "set_reminder", context.getString(R.string.tool_set_reminder), "Remind the user of something at a time, with a notification. Use this for every \"remind me\".",
                parameters(Triple("text", "string", "What to remember"), Triple("in_minutes?", "integer", "For a time from now on"), Triple("at?", "string", "Or the time: 18:30, tomorrow 9:00 or 2027-01-20 18:30")),
                harmless = true, once = true,
            ) {
                val text = it.text("text").trim().ifEmpty { throw ToolException("Say what to remind of") }
                val now = LocalDateTime.now()
                val time = it.number("in_minutes")?.takeIf { minutes -> minutes > 0 }?.let { minutes -> now.plusMinutes(minutes.toLong()) } ?: timeIn(it.text("at"), now)
                if (!time.isAfter(now)) throw ToolException("${readable(time)} is over. Now it is ${readable(now)}.")
                reminders.add(text, millis(time))
                "The reminder is set for ${readable(time)}" + if (reminders.isExact()) "" else ". It may come some minutes late, because Android does not allow exact times yet."
            },
            BuiltInTool("list_reminders", context.getString(R.string.tool_list_reminders), "List the reminders that are still to come.", harmless = true) {
                reminders.list().joinToString("\n") { reminder -> "${readable(local(reminder.at))}: ${reminder.text}" }.ifEmpty { "There are no reminders" }
            },
            BuiltInTool("cancel_reminder", context.getString(R.string.tool_cancel_reminder), "Cancel a reminder.", parameters(Triple("words", "string", "Words of its text")), harmless = true) {
                val words = it.text("words").lowercase().split(Regex("\\s+")).filter { word -> word.isNotEmpty() }
                val matching = reminders.list().filter { reminder -> words.isNotEmpty() && words.all { word -> word in reminder.text.lowercase() } }
                when (matching.size) {
                    0 -> throw ToolException("No reminder has these words. There are: ${reminders.list().joinToString("; ") { reminder -> reminder.text }}")
                    1 -> "Cancelled: ${matching.single().text}".also { reminders.delete(matching.single().id) }
                    else -> throw ToolException("Several reminders fit: ${matching.joinToString("; ") { reminder -> reminder.text }}. Use more words.")
                }
            },
        ),
        Personal.CALENDAR to listOf(
            BuiltInTool(
                "read_calendar", context.getString(R.string.tool_read_calendar), "Read the appointments in the user's calendar.",
                parameters(Triple("from?", "string", "First day, such as today, tomorrow or 2027-01-20. Without it, today."), Triple("days?", "integer", "How many days, normally 1")),
            ) {
                val from = dayIn(it.text("from"), LocalDate.now())
                val days = (it.number("days") ?: 1.0).toLong().coerceIn(1, 60)
                events(from, days).ifEmpty { "There is nothing in the calendar from ${DAY.format(from)} for $days ${if (days == 1L) "day" else "days"}" }
            },
            BuiltInTool(
                "add_event", context.getString(R.string.tool_add_event), "Add an appointment to the user's calendar. It understands days such as tomorrow or Monday. Choose a short title yourself.",
                parameters(Triple("title", "string", ""), Triple("start", "string", "For example 2027-01-20 18:30 or tomorrow 9:00"), Triple("minutes?", "integer", "How long, normally 60"), Triple("place?", "string", "")),
                once = true,
            ) { addEvent(it.text("title"), timeIn(it.text("start"), LocalDateTime.now()), (it.number("minutes") ?: 60.0).toLong().coerceIn(5, 14 * 24 * 60), it.text("place")) },
        ),
        Personal.CONTACTS to listOf(
            BuiltInTool("find_contact", context.getString(R.string.tool_find_contact), "Find the phone numbers and e-mail addresses of a person in the user's contacts.", parameters(Triple("name", "string", "The name or a part of it"))) { find(it.text("name")) },
        ),
        Personal.CALLS to listOf(
            // Not just "call": Gemma writes this word before every tool, and then never used it.
            BuiltInTool("make_call", context.getString(R.string.tool_call), "Call a phone number. For a name, get the number with find_contact first.", parameters(Triple("number", "string", "")), once = true, alwaysAsk = true) {
                val number = phoneNumber(it.text("number"))
                app.show(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)), "Calling $number")
            },
        ),
        Personal.MESSAGES to listOf(
            BuiltInTool(
                "send_sms", context.getString(R.string.tool_send_sms), "Send a text message (SMS). For a name, get the number with find_contact first.",
                parameters(Triple("number", "string", ""), Triple("text", "string", "The whole message")), once = true, alwaysAsk = true,
            ) {
                val (number, text) = phoneNumber(it.text("number")) to it.text("text").trim()
                if (text.isEmpty()) throw ToolException("The message is empty")
                val manager = context.getSystemService(SmsManager::class.java) ?: throw ToolException("This device cannot send text messages")
                manager.sendMultipartTextMessage(number, null, manager.divideMessage(text), null, null)
                "Handed the message to $number over to Android for sending"
            },
        ),
    )

    private suspend fun events(from: LocalDate, days: Long): String = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uri, from.atStartOfDay(zone).toInstant().toEpochMilli())
        ContentUris.appendId(uri, from.plusDays(days).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
        val columns = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION)
        val lines = mutableListOf<String>()
        context.contentResolver.query(uri.build(), columns, "${CalendarContract.Instances.VISIBLE} = 1", null, "${CalendarContract.Instances.BEGIN} ASC")?.use { found ->
            while (found.moveToNext() && lines.size < MOST) {
                val whole = found.getInt(3) == 1
                // Whole days are kept in UTC.
                val start = LocalDateTime.ofInstant(Instant.ofEpochMilli(found.getLong(1)), if (whole) ZoneId.of("UTC") else zone)
                val end = LocalDateTime.ofInstant(Instant.ofEpochMilli(found.getLong(2)), zone)
                val time = if (whole) "${DAY.format(start)}, all day" else "${DAY.format(start)}, ${TIME.format(start)} to ${TIME.format(end)}"
                lines += "$time: ${found.getString(0) ?: "No title"}" + found.getString(4).let { if (it.isNullOrBlank()) "" else " ($it)" }
            }
        }
        lines.joinToString("\n")
    }

    private suspend fun addEvent(title: String, start: LocalDateTime, minutes: Long, place: String): String = withContext(Dispatchers.IO) {
        if (title.isBlank()) throw ToolException("The appointment needs a title")
        val writable = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${CalendarContract.Calendars.VISIBLE} = 1"
        val (id, name) = context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME), writable, null, "${CalendarContract.Calendars.IS_PRIMARY} DESC",
        )?.use { if (it.moveToFirst()) it.getLong(0) to it.getString(1) else null } ?: throw ToolException("There is no calendar on this phone that can be changed")
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, id)
            put(CalendarContract.Events.TITLE, title.trim())
            put(CalendarContract.Events.DTSTART, millis(start))
            put(CalendarContract.Events.DTEND, millis(start.plusMinutes(minutes)))
            put(CalendarContract.Events.EVENT_TIMEZONE, ZoneId.systemDefault().id)
            if (place.isNotBlank()) put(CalendarContract.Events.EVENT_LOCATION, place.trim())
        }
        context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: throw ToolException("The calendar did not take the appointment")
        "Added \"${title.trim()}\" to the calendar \"$name\": ${readable(start)}, $minutes minutes"
    }

    private suspend fun find(name: String): String = withContext(Dispatchers.IO) {
        if (name.isBlank()) throw ToolException("There is no name")
        val found = linkedMapOf<String, MutableSet<String>>()
        val kinds = listOf(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI to ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Email.CONTENT_URI to ContactsContract.CommonDataKinds.Email.ADDRESS,
        )
        for ((uri, column) in kinds) {
            @SuppressLint("Recycle") // use closes it
            val rows = context.contentResolver.query(
                uri, arrayOf(ContactsContract.Contacts.DISPLAY_NAME, column), "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ? ESCAPE '\\'",
                arrayOf("%" + name.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"), ContactsContract.Contacts.DISPLAY_NAME,
            )
            rows?.use { while (it.moveToNext()) found.getOrPut(it.getString(0)) { linkedSetOf() } += it.getString(1) }
        }
        if (found.isEmpty()) "Nobody called \"$name\" is in the contacts" else found.entries.take(MOST).joinToString("\n") { (who, ways) -> "$who: ${ways.joinToString()}" }
    }

    private companion object {
        const val MOST = 30
    }
}

private val DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH)
private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

private fun readable(time: LocalDateTime) = "${DAY.format(time)}, ${TIME.format(time)}"
private fun millis(time: LocalDateTime) = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
private fun local(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())

/** Only digits, so that nothing like *21# gets through, which changes settings of the phone network. */
internal fun phoneNumber(text: String): String {
    val number = text.trim().replace(Regex("[\\s()./-]"), "")
    if (!Regex("\\+?\\d{3,15}").matches(number)) throw ToolException("\"$text\" is not a phone number. Use find_contact for a name.")
    return number
}

/** "today", "tomorrow", a weekday or a date. */
internal fun dayIn(text: String, today: LocalDate): LocalDate {
    val said = text.trim().lowercase(Locale.ROOT)
    if (said.isEmpty() || said == "today" || said == "now") return today
    if (said == "tomorrow") return today.plusDays(1)
    val weekday = java.time.DayOfWeek.entries.find { it.name.lowercase(Locale.ROOT) == said.removePrefix("next ").trim() }
    if (weekday != null) return generateSequence(today.plusDays(1)) { it.plusDays(1) }.first { it.dayOfWeek == weekday }
    return try {
        LocalDate.parse(said.take(10))
    } catch (_: DateTimeException) {
        throw ToolException("\"$text\" is not a day. Write it like 2027-01-20.")
    }
}

/** "18:30" means the next time that it is so late. */
internal fun timeIn(text: String, now: LocalDateTime): LocalDateTime {
    val found = Regex("(\\d{1,2}):(\\d{2})(?::\\d{2})?\\s*([ap]m)?\\b|\\b(\\d{1,2})\\s*([ap]m)\\b", RegexOption.IGNORE_CASE).find(text)
        ?: throw ToolException("\"$text\" has no time. Write it like 18:30, tomorrow 9:00 or 2027-01-20 18:30.")
    val half = (found.groupValues[3] + found.groupValues[5]).lowercase(Locale.ROOT)
    val said = (found.groupValues[1] + found.groupValues[4]).toInt()
    val hour = if (half.isEmpty()) said else said % 12 + if (half == "pm") 12 else 0
    val time = try {
        LocalTime.of(hour, found.groupValues[2].toIntOrNull() ?: 0)
    } catch (_: DateTimeException) {
        throw ToolException("\"${found.value}\" is not a time")
    }
    val day = text.take(found.range.first).trim().replace(Regex("(?<=\\d)[Tt]$|(^|\\s)at$|,$"), "").trim()
    if (day.isNotEmpty()) return dayIn(day, now.toLocalDate()).atTime(time)
    return now.toLocalDate().atTime(time).let { if (it.isAfter(now)) it else it.plusDays(1) }
}
