package com.paishe.updater.logic

/** Builds latest.json texts for the tests. */
object TestFeeds {
    const val SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    fun entry(
        pkg: String = Feed.PAISHE,
        code: Any? = 1000,
        name: Any? = "\"0.10.0\"",
        apk: String = "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/paishe-v0.10.0-arm64.apk",
        size: Any? = 36_123_456,
        sha: String = SHA,
        notes: String = "[\"Updates\", \"  Fixes  \"]",
    ): String = """{"package":"$pkg","versionCode":$code,"versionName":$name,"apk":"$apk","size":$size,"sha256":"$sha","notes":$notes}"""

    fun updaterEntry(code: Int = 1): String = entry(
        pkg = Feed.UPDATER, code = code, name = "\"1.0.$code\"",
        apk = "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/paishe-updater-v1.0.$code.apk", size = 1_234_567,
    )

    fun feed(vararg entries: String, schema: Any = 1): String =
        """{"schema":$schema,"tag":"v0.10.0","releasePage":"https://github.com/atharva26mane/paishe/releases/tag/v0.10.0","extra":{"x":[1,2]},"apps":[${entries.joinToString(",")}]}"""
}
