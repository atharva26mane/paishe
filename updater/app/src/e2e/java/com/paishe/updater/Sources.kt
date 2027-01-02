package com.paishe.updater

import android.content.Context
import com.paishe.updater.e2e.FolderSource
import com.paishe.updater.logic.Source
import java.io.File

/** e2e build type ONLY: feed and APKs from files/e2e-feed/ (see FolderSource). Release builds do not have this file. */
object Sources {
    /** The "offline" switch file decides instead, so CI controls it. */
    const val CHECKS_NETWORK = false

    fun make(context: Context): Source = FolderSource(File(context.filesDir, "e2e-feed"))
}
