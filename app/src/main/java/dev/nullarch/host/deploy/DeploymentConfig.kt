package dev.nullarch.host.deploy
import org.json.JSONArray
import org.json.JSONObject

data class EnvVariable(val name: String, val value: String = "", val required: Boolean = false)
data class DeploymentConfig(
 val projectName: String,
 val repositoryUrl: String,
 val category: String,
 val detectedStack: String,
 val buildCommand: String,
 val startCommand: String,
 val port: Int,
 val env: List<EnvVariable>,
 val detectedFiles: List<String> = emptyList(),
 val localPath: String = "",
 val aiAdvice: String = ""
) {
 fun toJson(): String {
  val envArray = JSONArray()
  env.forEach { envArray.put(JSONObject().put("name", it.name).put("value", it.value).put("required", it.required)) }
  val filesArray = JSONArray()
  detectedFiles.forEach { filesArray.put(it) }
  return JSONObject().put("schemaVersion", 1).put("projectName", projectName).put("repositoryUrl", repositoryUrl)
   .put("category", category).put("detectedStack", detectedStack).put("buildCommand", buildCommand)
   .put("startCommand", startCommand).put("port", port).put("env", envArray).put("detectedFiles", filesArray)
   .put("localPath", localPath).put("aiAdvice", aiAdvice).toString(2)
 }
 companion object {
  fun fromJson(raw: String): DeploymentConfig {
   val json = JSONObject(raw)
   val envArray = json.optJSONArray("env") ?: JSONArray()
   val env = (0 until envArray.length()).mapNotNull { index ->
    val item = envArray.optJSONObject(index) ?: return@mapNotNull null
    val key = item.optString("name").trim()
    if (key.isBlank()) null else EnvVariable(key, item.optString("value"), item.optBoolean("required"))
   }
   val files = json.optJSONArray("detectedFiles") ?: JSONArray()
   return DeploymentConfig(
    json.optString("projectName", "Imported project"), json.optString("repositoryUrl"),
    json.optString("category", "Custom Backend API"), json.optString("detectedStack", "Unknown"),
    json.optString("buildCommand"), json.optString("startCommand"), json.optInt("port", 8080).coerceIn(1, 65535),
    env, (0 until files.length()).map { files.optString(it) }, json.optString("localPath"), json.optString("aiAdvice")
   )
  }
  fun envToJson(env: List<EnvVariable>): String {
   val array = JSONArray()
   env.forEach { array.put(JSONObject().put("name", it.name).put("value", it.value).put("required", it.required)) }
   return array.toString()
  }
 }
}
