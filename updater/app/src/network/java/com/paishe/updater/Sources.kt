package com.paishe.updater

import android.content.Context
import com.paishe.updater.logic.NetworkSource
import com.paishe.updater.logic.SafeHttp
import com.paishe.updater.logic.Source

/** Release (and debug) builds: GitHub only, under the contract's network rules. There is no way to change this. */
object Sources {
    /** Whether to ask Android first if there is a network at all, for a quick "No internet". */
    const val CHECKS_NETWORK = true

    fun make(context: Context): Source = NetworkSource(SafeHttp("PaisheUpdater/${BuildConfig.VERSION_NAME} (Android)"))
}
