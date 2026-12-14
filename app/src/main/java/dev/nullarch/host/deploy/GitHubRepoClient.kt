package dev.nullarch.host.deploy
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream

data class RepositorySnapshot(val owner:String,val repository:String,val branch:String,val directory:File,val textFiles:Map<String,String>)

class GitHubRepoClient(private val context:Context) {
 suspend fun download(repositoryUrl:String):RepositorySnapshot = withContext(Dispatchers.IO) {
  val (owner,repo)=parseRepositoryUrl(repositoryUrl)
  val metadata=requestText("https://api.github.com/repos/$owner/$repo")
  val branch=JSONObject(metadata).optString("default_branch").ifBlank { "main" }
  val archiveUrl="https://api.github.com/repos/$owner/$repo/zipball/${encodePath(branch)}"
  val root=File(context.filesDir,"repositories/${owner}_$repo")
  if(root.exists()) root.deleteRecursively()
  if(!root.mkdirs() && !root.isDirectory) error("Не удалось создать каталог проекта")
  val connection=(URL(archiveUrl).openConnection() as HttpURLConnection).apply {
   connectTimeout=20_000; readTimeout=60_000; instanceFollowRedirects=true
   setRequestProperty("Accept","application/vnd.github+json")
   setRequestProperty("X-GitHub-Api-Version","2022-11-28")
   setRequestProperty("User-Agent","NullarcHost-Android")
  }
  try {
   val code=connection.responseCode
   if(code !in 200..299) error(httpError(code,connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()))
   var total=0L
   var entries=0
   ZipInputStream(BufferedInputStream(connection.inputStream)).use { zip ->
    while(true) {
     val entry=zip.nextEntry ?: break
     entries++
     if(entries>MAX_ENTRIES) error("Архив содержит слишком много файлов")
     val relative=entry.name.replace('\\','/').substringAfter('/',"")
     if(relative.isBlank()) { zip.closeEntry(); continue }
     val target=File(root,relative)
     val rootPath=root.canonicalFile.toPath()
     if(!target.canonicalFile.toPath().startsWith(rootPath)) error("Архив содержит недопустимый путь")
     if(entry.isDirectory) target.mkdirs() else {
      target.parentFile?.mkdirs()
      target.outputStream().use { output ->
       val buffer=ByteArray(DEFAULT_BUFFER_SIZE)
       while(true) {
        val count=zip.read(buffer)
        if(count<0) break
        total+=count
        if(total>MAX_UNCOMPRESSED_BYTES) error("Распакованный архив превышает лимит 300 МБ")
        output.write(buffer,0,count)
       }
      }
     }
     zip.closeEntry()
    }
   }
  } finally { connection.disconnect() }

  val collected=linkedMapOf<String,String>()
  var scanned=0
  root.walkTopDown().forEach { file ->
   if(!file.isFile || scanned>=MAX_TEXT_FILES) return@forEach
   val relative=file.relativeTo(root).invariantSeparatorsPath
   if(file.length()>MAX_TEXT_FILE_BYTES || !isTextCandidate(relative)) return@forEach
   val content=runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
   if('\u0000' !in content) { collected[relative]=content; scanned++ }
  }
  if(collected.isEmpty()) error("В архиве не найдены читаемые файлы проекта")
  RepositorySnapshot(owner,repo,branch,root,collected)
 }

 private fun parseRepositoryUrl(raw:String):Pair<String,String> {
  val url=runCatching { URL(raw.trim().removeSuffix(".git")) }.getOrElse { error("Некорректная ссылка GitHub") }
  if(url.protocol!="https" || url.host.lowercase() !in setOf("github.com","www.github.com")) error("Поддерживаются только публичные репозитории github.com")
  val parts=url.path.trim('/').split('/').filter(String::isNotBlank)
  if(parts.size<2 || !parts[0].matches(Regex("[A-Za-z0-9_.-]+")) || !parts[1].matches(Regex("[A-Za-z0-9_.-]+"))) {
   error("Ссылка должна иметь формат https://github.com/owner/repository")
  }
  return parts[0] to parts[1]
 }
 private fun requestText(url:String):String {
  val connection=(URL(url).openConnection() as HttpURLConnection).apply {
   connectTimeout=15_000; readTimeout=20_000
   setRequestProperty("Accept","application/vnd.github+json"); setRequestProperty("User-Agent","NullarcHost-Android")
  }
  try {
   val code=connection.responseCode
   if(code !in 200..299) error(httpError(code,connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()))
   return connection.inputStream.bufferedReader().use { it.readText() }
  } finally { connection.disconnect() }
 }
 private fun httpError(code:Int,body:String):String = when(code) {
  401,404 -> "Репозиторий не найден или он приватный. Сейчас поддерживаются публичные репозитории."
  403,429 -> "GitHub ограничил частоту запросов. Повторите попытку позже."
  else -> "GitHub вернул HTTP $code: ${body.take(180)}"
 }
 private fun encodePath(value:String)=URLEncoder.encode(value,"UTF-8").replace("+","%20")
 private fun isTextCandidate(path:String):Boolean {
  val name=path.substringAfterLast('/')
  return name in setOf("package.json","requirements.txt","pyproject.toml","Pipfile","Dockerfile","docker-compose.yml","docker-compose.yaml",".env.example",".env.sample","Procfile","index.html","main.py","app.py","bot.py","server.py","index.js","server.js") ||
   path.endsWith(".toml") || path.endsWith(".yml") || path.endsWith(".yaml") || path.endsWith(".json") ||
   path.endsWith(".py") || path.endsWith(".js") || path.endsWith(".ts") || path.endsWith(".mjs") ||
   path.endsWith(".cjs") || path.endsWith(".html") || path.endsWith(".md") || path.endsWith(".env")
 }
 companion object {
  private const val MAX_ENTRIES=10_000
  private const val MAX_UNCOMPRESSED_BYTES=300L*1024L*1024L
  private const val MAX_TEXT_FILE_BYTES=512L*1024L
  private const val MAX_TEXT_FILES=1_500
 }
}
