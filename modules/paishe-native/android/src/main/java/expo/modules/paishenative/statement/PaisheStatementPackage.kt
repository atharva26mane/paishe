package expo.modules.paishenative.statement

import android.content.Context
import expo.modules.core.interfaces.Package
import expo.modules.core.interfaces.ReactActivityLifecycleListener

/** Found by Expo autolinking (file name must end in Package.kt). Hooks Share → Paishe into the main activity. */
class PaisheStatementPackage : Package {
  override fun createReactActivityLifecycleListeners(activityContext: Context): List<ReactActivityLifecycleListener> =
    listOf(ShareLifecycleListener())
}
