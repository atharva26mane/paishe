package com.paishe.updater.logic

/** One app in latest.json: what the newest version is and where its APK is. */
data class AppRelease(
    val pkg: String,
    val versionCode: Long,
    val versionName: String,
    val apk: String,
    val size: Long,
    val sha256: String,
    val notes: List<String>,
) {
    val sizeMb: String get() = Feed.mb(size)
}

/** latest.json, checked. Only [parse] makes one, so every Feed in the app has passed all the contract rules. */
data class Feed(val tag: String?, val apps: List<AppRelease>) {
    fun app(pkg: String): AppRelease? = apps.firstOrNull { it.pkg == pkg }

    companion object {
        const val PAISHE = "com.paishe.app"
        const val UPDATER = "com.paishe.updater"

        /** The only address the feed is ever read from. */
        const val FEED_URL = "https://github.com/atharva26mane/paishe/releases/latest/download/latest.json"
        /** Opened in the browser only, never read by the app. */
        const val RELEASES_PAGE = "https://github.com/atharva26mane/paishe/releases/latest"

        const val MAX_FEED_BYTES = 64L * 1024
        const val MIN_APK = 100_000L
        private const val MB = 1024L * 1024

        /** Paishe is about 87 MB with every ABI; arm64 only is smaller, but leave room to grow. */
        fun maxSize(pkg: String): Long = if (pkg == PAISHE) 150 * MB else 30 * MB

        private val APK = Regex("^https://github\\.com/atharva26mane/paishe/releases/download/v[0-9]+\\.[0-9]+\\.[0-9]+/[A-Za-z0-9._-]{1,100}\\.apk$")
        private val SHA = Regex("^[0-9a-f]{64}$")

        fun isApkAddress(url: String): Boolean = APK.matches(url)

        fun mb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f MB", bytes / MB.toDouble())

        /** Throws [UpdateError.BadInfo] when anything in [text] breaks a rule. Nothing is downloaded then. */
        fun parse(text: String): Feed {
            if (text.toByteArray(Charsets.UTF_8).size > MAX_FEED_BYTES) throw UpdateError.BadInfo
            val root = try {
                Json.parse(text)
            } catch (e: JsonError) {
                throw UpdateError.BadInfo
            } as? Map<*, *> ?: throw UpdateError.BadInfo
            if (root["schema"] != 1L) throw UpdateError.BadInfo
            val list = root["apps"] as? List<*> ?: throw UpdateError.BadInfo
            if (list.isEmpty() || list.size > 2) throw UpdateError.BadInfo
            val apps = list.map { entry(it as? Map<*, *> ?: throw UpdateError.BadInfo) }
            if (apps.map { it.pkg }.toSet().size != apps.size) throw UpdateError.BadInfo
            return Feed(root["tag"] as? String, apps)
        }

        private fun entry(o: Map<*, *>): AppRelease {
            val pkg = o["package"] as? String ?: throw UpdateError.BadInfo
            if (pkg != PAISHE && pkg != UPDATER) throw UpdateError.BadInfo
            val code = o["versionCode"] as? Long ?: throw UpdateError.BadInfo
            if (code !in 1..Int.MAX_VALUE.toLong()) throw UpdateError.BadInfo
            val name = (o["versionName"] as? String)?.trim() ?: throw UpdateError.BadInfo
            if (name.isEmpty() || name.length > 40) throw UpdateError.BadInfo
            val apk = o["apk"] as? String ?: throw UpdateError.BadInfo
            if (!isApkAddress(apk)) throw UpdateError.BadInfo
            val sha = o["sha256"] as? String ?: throw UpdateError.BadInfo
            if (!SHA.matches(sha)) throw UpdateError.BadInfo
            val size = o["size"] as? Long ?: throw UpdateError.BadInfo
            if (size !in MIN_APK..maxSize(pkg)) throw UpdateError.BadInfo
            val rawNotes = o["notes"] ?: emptyList<Any?>()
            val notesList = rawNotes as? List<*> ?: throw UpdateError.BadInfo
            if (notesList.size > 20) throw UpdateError.BadInfo
            val notes = notesList.map { (it as? String ?: throw UpdateError.BadInfo).trim().take(300) }.filter { it.isNotEmpty() }
            return AppRelease(pkg, code, name, apk, size, sha, notes)
        }
    }
}
