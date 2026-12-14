package dev.nullarch.host.deploy
interface LocalLlmEngine {
 val isAvailable:Boolean
 fun analyze(repositorySummary:String):String?
}
/** Optional JNI seam. The heuristic analyzer remains available without a bundled native library/model. */
class NativeLlamaCppBridge:LocalLlmEngine {
 override val isAvailable:Boolean get()=loaded
 override fun analyze(repositorySummary:String):String? =
  if(!loaded) null else runCatching { nativeAnalyze(repositorySummary) }.getOrNull()?.takeIf(String::isNotBlank)
 private external fun nativeAnalyze(prompt:String):String
 companion object {
  private val loaded:Boolean=runCatching { System.loadLibrary("nullarch_llama"); true }.getOrDefault(false)
 }
}
