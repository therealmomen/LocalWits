package com.localmind.app.code

/** A line of a comparison. The numbers are null where the line does not exist; a gap stands for lines that are the same. */
data class DiffLine(val kind: Kind, val text: String, val old: Int?, val new: Int?) {
    enum class Kind { SAME, REMOVED, ADDED, GAP }
}

/** A file that differs from the checkpoint. [before] is null for a new file, [after] for a deleted one. */
data class FileChange(val path: String, val before: String?, val after: String?)

/** Compares by lines and leaves out what is far from any change. */
internal fun diff(before: String, after: String, around: Int = 3): List<DiffLine> {
    val a = if (before.isEmpty()) emptyList() else before.lines()
    val b = if (after.isEmpty()) emptyList() else after.lines()
    var start = 0
    while (start < a.size && start < b.size && a[start] == b[start]) start++
    var end = 0
    while (end < a.size - start && end < b.size - start && a[a.size - 1 - end] == b[b.size - 1 - end]) end++
    val n = a.size - start - end
    val m = b.size - start - end
    val lines = mutableListOf<DiffLine>()
    fun same(i: Int, j: Int) = lines.add(DiffLine(DiffLine.Kind.SAME, a[i], i + 1, j + 1))
    fun removed(i: Int) = lines.add(DiffLine(DiffLine.Kind.REMOVED, a[i], i + 1, null))
    fun added(j: Int) = lines.add(DiffLine(DiffLine.Kind.ADDED, b[j], null, j + 1))
    for (i in 0 until start) same(i, i)
    if (n.toLong() * m > MAX_CELLS) {
        for (i in 0 until n) removed(start + i)
        for (j in 0 until m) added(start + j)
    } else {
        // The longest lines in common, counted from the end.
        val common = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            common[i][j] = if (a[start + i] == b[start + j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
        }
        var i = 0
        var j = 0
        while (i < n || j < m) {
            if (i < n && j < m && a[start + i] == b[start + j]) same(start + i++, start + j++)
            else if (i < n && (j == m || common[i + 1][j] >= common[i][j + 1])) removed(start + i++)
            else added(start + j++)
        }
    }
    for (k in end downTo 1) same(a.size - k, b.size - k)

    val near = BooleanArray(lines.size)
    lines.forEachIndexed { at, line -> if (line.kind != DiffLine.Kind.SAME) for (k in maxOf(0, at - around)..minOf(lines.size - 1, at + around)) near[k] = true }
    return buildList {
        lines.forEachIndexed { at, line ->
            if (near[at]) add(line) else if (lastOrNull()?.kind != DiffLine.Kind.GAP) add(DiffLine(DiffLine.Kind.GAP, "", null, null))
        }
    }.let { if (it.all { line -> line.kind == DiffLine.Kind.GAP }) emptyList() else it }
}

private const val MAX_CELLS = 4_000_000L

enum class Token { COMMENT, STRING, NUMBER, KEYWORD, TAG }

/** A part of a text that gets a colour. */
data class Highlight(val start: Int, val end: Int, val token: Token)

/** Finds what to colour. It knows the look of code and not each language, which is enough for reading. */
internal fun highlight(text: String, extension: String): List<Highlight> {
    val kind = extension.lowercase()
    if (kind in setOf("md", "txt", "csv", "log", "")) return emptyList()
    val markup = kind in setOf("html", "htm", "xml", "svg", "vue")
    val hash = kind in setOf("py", "sh", "rb", "yaml", "yml", "toml", "properties", "r", "pl")
    // Possessive, so that a long text cannot end in endless attempts.
    val parts = listOfNotNull(
        "(<!--[\\s\\S]*?(?:-->|\\z)|/\\*[\\s\\S]*?(?:\\*/|\\z)" + (if (hash) "|(?<![\\w\$&])#[^\\n]*+" else "") + (if (hash || kind == "css") "" else "|(?<![:\\w])//[^\\n]*+") + ")",
        "(\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+'|`(?:[^`\\\\]++|\\\\[\\s\\S])*+`)",
        "((?<![\\w.])\\d[\\w.]*+)",
        "(\\b(?:$KEYWORDS)\\b)",
        if (markup) "(</?[A-Za-z][\\w:-]*+)" else null,
    )
    return Regex(parts.joinToString("|")).findAll(text).map { match ->
        val token = Token.entries[(1 until match.groups.size).first { match.groups[it] != null } - 1]
        Highlight(match.range.first, match.range.last + 1, token)
    }.toList()
}

private const val KEYWORDS = "abstract|and|as|async|await|break|case|catch|class|companion|const|continue|data|def|default|delete|do|elif|else|enum|export|extends|extern|false|False|final|" +
    "finally|fn|for|from|fun|func|function|if|impl|implements|import|in|instanceof|interface|internal|is|lambda|let|match|mod|mut|namespace|new|nil|None|not|null|object|of|or|override|" +
    "package|private|protected|pub|public|raise|return|sealed|self|static|struct|super|suspend|switch|this|throw|true|True|try|type|typeof|undefined|use|val|var|void|when|while|with|yield"
