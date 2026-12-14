package dev.nullarch.host.runtime
import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
class AlpineRuntimeInstaller(context:Context) {
 private val dir=File(context.filesDir,"runtime")
 val rootfs=File(dir,"rootfs")
 val proot=File(dir,"bin/proot")
 fun installed()=proot.canExecute() && File(rootfs,"bin/sh").isFile && File(rootfs,"etc/alpine-release").isFile
 suspend fun install(progress:(String)->Unit={})=withContext(Dispatchers.IO) {
  require(Build.SUPPORTED_ABIS.contains("arm64-v8a")) { "Поддерживается только ARM64 (arm64-v8a)." }
  dir.mkdirs(); progress("Загрузка PRoot ARM64")
  download("https://skirsten.github.io/proot-portable-android-binaries/aarch64/proot",proot,20L*1024*1024)
  val header=ByteArray(20).also { b -> proot.inputStream().use { it.read(b) } }
  require(header.size==20 && header[0]==0x7f.toByte() && header[1]==69.toByte() && header[2]==76.toByte() && header[3]==70.toByte() && header[18]==183.toByte()) { "Некорректный ELF ARM64 PRoot." }
  proot.setExecutable(true,true)
  val base="https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64"
  val name="alpine-minirootfs-3.25.0-aarch64.tar.gz"
  val archive=File(dir,"alpine.tar.gz"); val checksum=File(dir,"alpine.sha256")
  progress("Загрузка Alpine Linux 3.25.0")
  download("$base/$name",archive,32L*1024*1024); download("$base/$name.sha256",checksum,4096)
  val expected=checksum.readText().trim().substringBefore(' ').lowercase()
  require(expected.length==64 && expected==sha256(archive)) { "SHA-256 rootfs не совпадает." }
  progress("Распаковка Alpine rootfs")
  val stage=File(dir,"rootfs-stage"); stage.deleteRecursively(); stage.mkdirs()
  TarArchiveInputStream(BufferedInputStream(FileInputStream(archive))).use { tar ->
   while(true) {
    val entry=tar.nextTarEntry ?: break
    val out=File(stage,entry.name)
    require(out.canonicalFile.toPath().startsWith(stage.canonicalFile.toPath())) { "Небезопасный путь в архиве." }
    when {
     entry.isDirectory -> out.mkdirs()
     entry.isSymbolicLink -> { out.parentFile?.mkdirs(); runCatching { java.nio.file.Files.createSymbolicLink(out.toPath(),File(entry.linkName).toPath()) } }
     entry.isFile -> {
      out.parentFile?.mkdirs(); FileOutputStream(out).use { tar.copyTo(it) }
      out.setReadable((entry.mode and 292)!=0,false)
      out.setWritable((entry.mode and 146)!=0,false)
      out.setExecutable((entry.mode and 73)!=0,false)
     }
    }
   }
  }
  require(File(stage,"bin/sh").isFile && File(stage,"etc/alpine-release").isFile) { "Архив Alpine повреждён." }
  rootfs.deleteRecursively(); check(stage.renameTo(rootfs)) { "Не удалось установить rootfs." }
  File(rootfs,"etc/resolv.conf").writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
  archive.delete(); checksum.delete(); progress("Alpine и PRoot готовы")
 }
 private fun download(url:String,target:File,limit:Long) {
  target.parentFile?.mkdirs(); val part=File(target.parentFile,target.name+".part")
  val c=URL(url).openConnection() as HttpURLConnection
  try {
   c.connectTimeout=20000; c.readTimeout=120000; c.setRequestProperty("User-Agent","NullarcHost/0.2")
   check(c.responseCode in 200..299) { "HTTP загрузки: ${c.responseCode}" }
   c.inputStream.use { input -> FileOutputStream(part).use { output ->
    val b=ByteArray(65536); var total=0L
    while(true) { val n=input.read(b); if(n<0) break; total+=n; require(total<=limit) { "Файл превышает лимит размера." }; output.write(b,0,n) }
    output.fd.sync()
   } }
  } finally { c.disconnect() }
  check(part.renameTo(target)) { "Не удалось сохранить загрузку." }
 }
 private fun sha256(file:File):String {
  val md=MessageDigest.getInstance("SHA-256")
  file.inputStream().use { input -> val b=ByteArray(65536); while(true) { val n=input.read(b); if(n<0) break; md.update(b,0,n) } }
  return md.digest().joinToString("") { "%02x".format(it) }
 }
}