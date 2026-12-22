package expo.modules.paishenative.core

/** Tells the JS app (if it is running) that data changed, so screens refresh. */
object DataBus {
  @Volatile var listener: ((String) -> Unit)? = null

  fun changed(what: String) {
    try {
      listener?.invoke(what)
    } catch (_: Throwable) {
    }
  }
}
