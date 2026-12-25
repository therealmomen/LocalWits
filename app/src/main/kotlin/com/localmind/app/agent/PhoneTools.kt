package com.localmind.app.agent

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject
import javax.inject.Singleton

internal fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.content.orEmpty()
internal fun JsonObject.number(name: String): Long? = (this[name] as? JsonPrimitive)?.longOrNull

/** Makes one word of the shell out of any text. */
internal fun quoted(text: String) = "'" + text.replace("'", "'\\''") + "'"

/** Tools that control the phone through Shizuku. */
@Singleton
class PhoneTools @Inject constructor(private val shell: ShizukuShell) {

    val all: List<AgentTool> = listOf(
        BuiltInTool(
            "run_shell", "Shell command",
            "Run a command in the shell of this Android phone, with the rights of ADB (not root). Returns its output.",
            parameters(Triple("command", "string", "The command"), Triple("timeout_seconds?", "integer", "At most 300, normally 30")),
        ) { shell.run(it.text("command"), (it.number("timeout_seconds") ?: 30).coerceIn(1, 300).toInt()) },
        BuiltInTool(
            "read_screen", "Read the screen",
            "List the texts and buttons that are on the screen right now, with the position of each one for tap_screen.",
        ) {
            val file = "/data/local/tmp/localwits-screen.xml"
            screenText(shell.run("uiautomator dump $file >/dev/null && cat $file; code=$?; rm -f $file; exit \$code"))
        },
        BuiltInTool(
            "tap_screen", "Tap the screen", "Tap a position on the screen. Get positions from read_screen first.",
            parameters(Triple("x", "integer", "Pixels from the left"), Triple("y", "integer", "Pixels from the top"), Triple("long?", "boolean", "Hold it for a second")),
        ) {
            val (x, y) = it.number("x") to it.number("y")
            if (it.text("long") == "true") shell.run("input swipe $x $y $x $y 1000") else shell.run("input tap $x $y")
        },
        BuiltInTool(
            "swipe_screen", "Swipe", "Swipe or scroll on the screen from one position to another.",
            parameters(
                Triple("from_x", "integer", ""), Triple("from_y", "integer", ""), Triple("to_x", "integer", ""), Triple("to_y", "integer", ""),
            ),
        ) { shell.run("input swipe ${it.number("from_x")} ${it.number("from_y")} ${it.number("to_x")} ${it.number("to_y")} 300") },
        BuiltInTool(
            "type_text", "Type text", "Type text into the field that has the focus. Only English letters, digits and signs work.",
            parameters(Triple("text", "string", "")),
        ) {
            val text = it.text("text")
            if (text.any { c -> c.code !in 32..126 }) throw ToolException("Android can only type English letters, digits and signs this way")
            shell.run("input text ${quoted(text.replace(" ", "%s"))}")
        },
        BuiltInTool(
            "press_key", "Press a key", "Press a key of the phone.",
            """{"type":"object","properties":{"key":{"type":"string","enum":["BACK","HOME","APP_SWITCH","ENTER","DEL","TAB","WAKEUP","SLEEP","VOLUME_UP","VOLUME_DOWN","MEDIA_PLAY_PAUSE","MEDIA_NEXT","MEDIA_PREVIOUS"]}},"required":["key"]}""",
        ) { shell.run("input keyevent KEYCODE_${it.text("key")}") },
        BuiltInTool(
            "stop_app", "Stop an app", "Force an app to stop.",
            parameters(Triple("package", "string", "Name of the package, from list_apps")),
        ) { shell.run("am force-stop ${packageName(it)}") },
        BuiltInTool(
            "install_app", "Install an app", "Install an APK file that is on the phone.",
            parameters(Triple("path", "string", "Full path of the file, for example /sdcard/Download/app.apk")),
        ) {
            // The installer may not read the shared storage itself.
            val path = quoted(it.text("path"))
            shell.run("cat $path | pm install -r -S \$(stat -c %s $path)", 180)
        },
        BuiltInTool(
            "uninstall_app", "Remove an app", "Remove an app and its data from the phone. This cannot be undone.",
            parameters(Triple("package", "string", "Name of the package, from list_apps")),
        ) { shell.run("pm uninstall --user 0 ${packageName(it)}", 60) },
        BuiltInTool(
            "change_setting", "Change a system setting", "Change a setting of Android, as with the command \"settings put\".",
            """{"type":"object","properties":{"group":{"type":"string","enum":["system","secure","global"]},"name":{"type":"string","description":"For example screen_brightness"},"value":{"type":"string"}},"required":["group","name","value"]}""",
        ) {
            val setting = "${it.text("group")} ${quoted(it.text("name"))}"
            shell.run("echo \"Before: \$(settings get $setting)\"; settings put $setting ${quoted(it.text("value"))} && echo \"Now: \$(settings get $setting)\"")
        },
        BuiltInTool(
            "change_permission", "Change a permission of an app", "Give an app a permission, or take it away.",
            parameters(
                Triple("package", "string", "Name of the package, from list_apps"),
                Triple("permission", "string", "For example android.permission.CAMERA"), Triple("allowed", "boolean", ""),
            ),
        ) { shell.run("pm ${if (it.text("allowed") == "true") "grant" else "revoke"} ${packageName(it)} ${quoted(it.text("permission"))}") },
    )

    private fun packageName(arguments: JsonObject): String {
        val name = arguments.text("package")
        if (!Regex("[A-Za-z0-9_.]+").matches(name)) throw ToolException("\"$name\" is not the name of a package. Use list_apps to find it.")
        return name
    }
}

/** What a model needs to know of the screen: one line for each text or button. */
internal fun screenText(dump: String): String {
    val xml = dump.substring(dump.indexOf('<').coerceAtLeast(0))
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    val lines = mutableListOf<String>()
    var app = ""
    try {
        parser.setInput(xml.reader())
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "node") continue
            fun value(name: String) = parser.getAttributeValue(null, name).orEmpty()
            if (app.isEmpty()) app = value("package")
            val label = value("text").ifBlank { value("content-desc") }.replace('\n', ' ').trim()
            val (editable, clickable) = value("class").endsWith("EditText") to (value("clickable") == "true")
            if (label.isEmpty() && !editable) continue
            val edges = Regex("\\d+").findAll(value("bounds")).map { it.value.toInt() }.toList()
            if (edges.size != 4 || edges[2] <= edges[0] || edges[3] <= edges[1]) continue
            val kind = when {
                editable -> "field"
                value("checkable") == "true" -> if (value("checked") == "true") "switch, on" else "switch, off"
                clickable -> "button"
                else -> "text"
            }
            lines += "(${(edges[0] + edges[2]) / 2},${(edges[1] + edges[3]) / 2}) $kind: ${label.take(200)}"
        }
    } catch (_: org.xmlpull.v1.XmlPullParserException) {
        throw ToolException("The screen could not be read. It may be moving, or be protected.")
    }
    if (lines.isEmpty()) return "App on the screen: $app. It shows no text."
    return "App on the screen: $app\n" + lines.joinToString("\n")
}
