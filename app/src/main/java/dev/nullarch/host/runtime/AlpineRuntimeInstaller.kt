package dev.nullarch.host.runtime
import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class AlpineRuntimeInstaller(context: Context) {
 private val dir=File(context.filesDir,"runtime")
 val rootfs=File(dir,"rootfs")
 // Android may mount app-private files without executable permission.
 // Ship PRoot as an extracted JNI library in nativeLibraryDir instead.
 val proot=File(context.applicationInfo.nativeLibraryDir,"libproot.so")
 val prootLoader=File(context.applicationInfo.nativeLibraryDir,"libproot-loader.so")
 fun installed()=proot.canExecute() && prootLoader.canExecute() && File(rootfs,"bin/sh").isFile && File(rootfs,"etc/alpine-release").isFile

 suspend fun install(progress:(String)->Unit={})=withContext(Dispatchers.IO) {
  require(Build.SUPPORTED_ABIS.contains("arm64-v8a")) { "Поддерживается только ARM64 (arm64-v8a)." }
  dir.mkdirs()
  progress("Проверка встроенного PRoot ARM64")
  require(proot.isFile && proot.canExecute()) { "Встроенный PRoot отсутствует или не исполняемый. Переустановите APK NullarcHost." }
  require(prootLoader.isFile && prootLoader.canExecute()) { "PROOT_LOADER отсутствует. Установите актуальную сборку NullarcHost." }
  val header=ByteArray(20).also { b -> proot.inputStream().use { it.read(b) } }
  require(header.size==20 && header[0]==0x7f.toByte() && header[1]==69.toByte() && header[2]==76.toByte() && header[3]==70.toByte() && header[18]==183.toByte()) { "Некорректный ELF ARM64 PRoot в APK." }
  val base="https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64"
  val archive=File(dir,"alpine.tar.gz")
  val checksum=File(dir,"alpine.sha256")
  val name="alpine-minirootfs-3.25.0-aarch64.tar.gz"
  progress("Загрузка Alpine Linux 3.25.0")
  download("$base/$name",archive,32L*1024*1024)
  download("$base/$name.sha256",checksum,4096)
  val expected=checksum.readText().trim().substringBefore(' ').lowercase()
  require(expected.length==64 && expected==sha256(archive)) { "SHA-256 rootfs не совпадает." }
  progress("Распаковка Alpine rootfs")
  val stage=File(dir,"rootfs-stage")
  stage.deleteRecursively()
  stage.mkdirs()
  val pendingLinks=mutableListOf<Pair<File,String>>()
  BufferedInputStream(FileInputStream(archive)).use { fileInput ->
   GzipCompressorInputStream(fileInput).use { gzipInput ->
    TarArchiveInputStream(gzipInput).use { tar ->
     while(true) {
      val entry=tar.nextTarEntry ?: break
      val relative=entry.name.removePrefix("./").trimStart('/')
      if(relative.isBlank()) continue
      val out=File(stage,relative)
      require(out.canonicalFile.toPath().startsWith(stage.canonicalFile.toPath())) { "Небезопасный путь в архиве." }
      when {
       entry.isDirectory -> {
        out.mkdirs()
        out.setReadable(true,true)
        out.setWritable(true,true)
        out.setExecutable(true,true)
       }
       entry.isSymbolicLink -> {
        out.parentFile?.mkdirs()
        // Android may retain a dangling /bin/sh symlink that cannot be followed.
        // Recreate /bin/sh as a real BusyBox copy after all archive links are processed.
        if (relative != "bin/sh") pendingLinks.add(out to entry.linkName)
       }
       entry.isFile -> {
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { tar.copyTo(it) }
        // Android must retain write access while links and rootfs files are prepared.
        out.setReadable((entry.mode and 292)!=0,true)
        out.setWritable(true,true)
        out.setExecutable((entry.mode and 73)!=0,true)
       }
      }
     }
    }
   }
  }
  pendingLinks.forEach { (link,targetName) ->
   val target=File(link.parentFile,targetName).canonicalFile
   require(target.toPath().startsWith(stage.canonicalFile.toPath())) { "Небезопасная символическая ссылка в Alpine." }
   link.parentFile?.setWritable(true,true)
   java.nio.file.Files.createSymbolicLink(link.toPath(),java.io.File(targetName).toPath())
  }
  val shell=File(stage,"bin/sh")
  val busybox=File(stage,"bin/busybox")
  require(busybox.isFile) { "В Alpine rootfs отсутствует исполняемый bin/busybox." }
  // Avoid Android symlink handling for the shell entry: install a real BusyBox copy.
  // BusyBox selects the shell applet from argv[0], so the /bin/sh filename is sufficient.
  try {
   java.nio.file.Files.deleteIfExists(shell.toPath())
   shell.parentFile?.setWritable(true,true)
   busybox.copyTo(shell,overwrite=true)
   shell.setReadable(true,true)
   shell.setWritable(true,true)
   shell.setExecutable(true,true)
  } catch (e: Exception) {
   throw IOException("Не удалось подготовить исполняемый /bin/sh из BusyBox: " + (e.message ?: e.javaClass.simpleName),e)
  }
  require(busybox.isFile && shell.isFile && File(stage,"etc/alpine-release").isFile) {
   "Rootfs Alpine неполный: bin/busybox=" + busybox.exists() + ", bin/sh=" + shell.exists() + ", etc/alpine-release=" + File(stage,"etc/alpine-release").exists()
  }
  rootfs.deleteRecursively()
  check(stage.renameTo(rootfs)) { "Не удалось установить rootfs." }
  File(rootfs,"etc/resolv.conf").writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
  archive.delete()
  checksum.delete()
  progress("Alpine и PRoot готовы")
 }

 suspend fun ensurePackages(stack:String,progress:(String)->Unit={})=withContext(Dispatchers.IO) {
  val key=when {
   stack.contains("Node.js",true) -> "node"
   stack.contains("Python",true) || stack.contains("Static Web",true) -> "python"
   stack.contains("Docker",true) -> throw IllegalArgumentException("Docker runtime не поддерживается в PRoot.")
   else -> "base"
  }
  val marker=File(dir,"packages-$key.ok")
  if(marker.isFile) return@withContext
  val hostTmp=File(dir,"tmp").apply { mkdirs(); setReadable(true,false); setWritable(true,false); setExecutable(true,false) }
  require(hostTmp.isDirectory && hostTmp.canWrite()) { "Не удалось подготовить временный каталог PRoot." }
  val guestTmp=File(rootfs,"tmp")
  if(!guestTmp.exists()) guestTmp.mkdirs()
  guestTmp.setReadable(true,false); guestTmp.setWritable(true,false); guestTmp.setExecutable(true,false)
  progress("Установка системных пакетов: $key")
  val packages=when(key) {
   "node" -> listOf("ca-certificates","curl","git","bash","nodejs","npm")
   "python" -> listOf("ca-certificates","curl","git","bash","python3","py3-pip")
   else -> listOf("ca-certificates","curl","git","bash")
  }
  // APK's TLS verification can fail inside Android PRoot on devices whose
  // app sandbox cannot expose the platform CA store to musl. Use Alpine's
  // official HTTP mirror for the bootstrap package transaction; package
  // signatures are still verified by apk against the keys shipped in rootfs.
  val repositories=File(rootfs,"etc/apk/repositories")
  repositories.parentFile?.mkdirs()
  repositories.writeText(
   "http://dl-cdn.alpinelinux.org/alpine/v3.25/main\n" +
   "http://dl-cdn.alpinelinux.org/alpine/v3.25/community\n"
  )
  val cache=File(hostTmp,"apk-cache").apply { mkdirs(); setReadable(true,false); setWritable(true,false); setExecutable(true,false) }
  val apkDirs=listOf(File(rootfs,"var/cache/apk"),File(rootfs,"lib/apk/db"),File(rootfs,"etc/apk"))
  apkDirs.forEach { it.mkdirs(); it.setReadable(true,false); it.setWritable(true,false); it.setExecutable(true,false) }
  val prefix=listOf(proot.absolutePath,"-0","-r",rootfs.absolutePath,"-b","/dev","-b","/proc","-b","/sys","-b","/sys","-b","${hostTmp.absolutePath}:/tmp")
  runCommand(prefix+listOf("/bin/sh","-c","/sbin/apk --cache-dir /tmp/apk-cache update"),180,hostTmp)
  runCommand(prefix+listOf("/bin/sh","-c","/sbin/apk --cache-dir /tmp/apk-cache add --no-cache "+packages.joinToString(" ") { shellQuote(it) }),300,hostTmp)
  marker.writeText(packages.joinToString("\n"))
 }

 private fun runCommand(command:List<String>,timeout:Long,hostTmp:File) {
  val process=ProcessBuilder(command).apply {
   environment()["PROOT_LOADER"]=prootLoader.absolutePath
   environment()["PROOT_NO_SECCOMP"]="1"
   environment()["PROOT_TMP_DIR"]=hostTmp.absolutePath
   environment()["TMPDIR"]="/tmp"
   environment()["TMP"]= "/tmp"
   environment()["TEMP"]="/tmp"
  }.redirectErrorStream(true).start()
  val output=ByteArrayOutputStream()
  val reader=Thread {
   process.inputStream.use { input ->
    val buffer=ByteArray(4096)
    while(true) { val n=input.read(buffer); if(n<0) break; if(output.size()<262144) output.write(buffer,0,n) }
   }
  }
  reader.start()
  if(!process.waitFor(timeout,TimeUnit.SECONDS)) {
   process.destroyForcibly()
   reader.join(2000)
   throw IOException("Тайм-аут apk.")
  }
  reader.join(2000)
  check(process.exitValue()==0) { "Ошибка apk: " + output.toString("UTF-8").takeLast(3000) }
 }

 private fun shellQuote(value:String) = "'"+value.replace("'","'\\\\''")+"'"

 private fun download(url:String,target:File,limit:Long) {
  target.parentFile?.mkdirs()
  val part=File(target.parentFile,target.name+".part")
  val c=URL(url).openConnection() as HttpURLConnection
  try {
   c.connectTimeout=20000
   c.readTimeout=120000
   c.setRequestProperty("User-Agent","NullarcHost/0.3")
   check(c.responseCode in 200..299) { "HTTP загрузки: " + c.responseCode }
   c.inputStream.use { input ->
    FileOutputStream(part).use { output ->
     val b=ByteArray(65536)
     var total=0L
     while(true) { val n=input.read(b); if(n<0) break; total+=n; require(total<=limit) { "Файл превышает лимит размера." }; output.write(b,0,n) }
     output.fd.sync()
    }
   }
  } finally { c.disconnect() }
  check(part.renameTo(target)) { "Не удалось сохранить загрузку." }
 }
 private fun sha256(file:File):String {
  val md=MessageDigest.getInstance("SHA-256")
  file.inputStream().use { input ->
   val b=ByteArray(65536)
   while(true) { val n=input.read(b); if(n<0) break; md.update(b,0,n) }
  }
  return md.digest().joinToString("") { "%02x".format(it) }
 }
}