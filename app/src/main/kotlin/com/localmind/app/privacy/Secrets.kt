package com.localmind.app.privacy

/** Beginnings that services give their keys, so that these can be found. */
private val KNOWN = Regex(
    """(?<![A-Za-z0-9])(sk-[\w-]{16,}|gsk_\w{16,}|(ghp|gho|ghu|ghs|ghr)_\w{20,}|github_pat_\w{20,}|glpat-[\w-]{16,}|hf_\w{16,}|nvapi-[\w-]{16,}|""" +
        """(AKIA|ASIA)[A-Z0-9]{16}|AIza[\w-]{30,}|xox[abposr]-[\w-]{10,}|(sk|rk|pk)_(live|test)_\w{16,}|xai-\w{16,}|lw-[\w-]{24,}|eyJ[\w-]{10,}\.eyJ[\w-]{10,}\.[\w-]{10,})""" +
        """|-----BEGIN [A-Z ]*PRIVATE KEY-----""",
)

private const val WORDS = "password|passwort|passwd|passcode|passphrase|kennwort|contraseña|mot de passe|pwd|pin code|pin|secret|token|api[ _-]?key|access[ _-]?key|" +
    "private[ _-]?key|كلمة السر|كلمة المرور|الرقم السري|باسورد"

/** "password: x" and "API_KEY=x". */
private val ASSIGNED = Regex("""(?<![\p{L}])[\w-]*?($WORDS)["']?\s*[:=]\s*["'`]?([^\s"'`,;]{4,})""", RegexOption.IGNORE_CASE)

/** "my password is x". Only with a digit or a sign in it, or else "the password is wrong" would count. */
private val TOLD = Regex("""(?<![\p{L}])($WORDS)\s+(is|ist|es|est|هي|هو)\s+["'`]?([^\s"'`]{4,})""", RegexOption.IGNORE_CASE)

/** What stands there in code and in forms that nobody has filled in. */
private val HARMLESS = Regex("""(string|str|text|varchar|char|null|none|nil|true|false|required|optional|undefined|int|integer|number|any|bytes?|object)\W*|[*•.x…]+|[<$\[{(].*|.*[(\[].*""", RegexOption.IGNORE_CASE)

private val LONG_WORD = Regex("""(?<![\w/.+-])[A-Za-z0-9_-]{32,}(?![\w/.+-])""")

/** Whether a text seems to contain a password or a key. It can be wrong in both directions. */
internal fun seemsSecret(text: String): Boolean =
    KNOWN.containsMatchIn(text) ||
        ASSIGNED.findAll(text).any { !HARMLESS.matches(it.groupValues[2]) } ||
        TOLD.findAll(text).any { found -> found.groupValues[3].trimEnd('.', '!', '?', ')').any { !it.isLetter() && it != '-' && it != '\'' } } ||
        LONG_WORD.findAll(text).any { found -> found.value.let { word -> word.any(Char::isUpperCase) && word.any(Char::isLowerCase) && word.count(Char::isDigit) >= 3 } }
