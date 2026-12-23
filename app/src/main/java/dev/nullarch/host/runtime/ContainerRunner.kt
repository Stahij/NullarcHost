package dev.nullarch.host.runtime
import android.content.Context
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class ContainerRunner(private val context:Context) {
 private val runtime=AlpineRuntimeInstaller(context)
 suspend fun start(id:Long,localPath:String,stack:String,build:String,start:String,envJson:String,port:Int):Process {
  if(!runtime.installed()) runtime.install()
  runtime.ensurePackages(stack)
  val root=File(context.filesDir,"repositories").canonicalFile
  val project=File(localPath).canonicalFile
  require(project.isDirectory && project.toPath().startsWith(root.toPath())) { "Локальная копия проекта отсутствует." }
  require(start.isNotBlank()) { "Команда запуска не задана." }
  val relative=project.relativeTo(root).invariantSeparatorsPath
  val guest="/host/repositories/$relative"
  val script=File(project,".nullarchhost-run.sh")
  script.writeText(buildString {
   append("#!/bin/sh\nset -e\n")
   val vars=JSONArray(envJson)
   for(i in 0 until vars.length()) {
    val item=vars.optJSONObject(i) ?: continue
    val key=item.optString("name")
    if(key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) append("export $key=").append(quote(item.optString("value"))).append("\n")
   }
   append("export HOST=0.0.0.0\n")
   append("export HOSTNAME=0.0.0.0\n")
   append("export BIND_ADDRESS=0.0.0.0\n")
   append("export PORT=").append(port.coerceIn(1,65535)).append("\n")
   append("export FLASK_RUN_HOST=0.0.0.0\n")
   append("export FLASK_RUN_PORT=").append(port.coerceIn(1,65535)).append("\n")
   append("cd ").append(quote(guest)).append("\n")
   if(build.isNotBlank()) append("echo '[NullarcHost] build'\n").append(build).append("\n")
   append("echo '[NullarcHost] start'\n").append(start).append("\n")
  })
  script.setReadable(true,true)
  val tmp=File(context.filesDir,"runtime/tmp").apply { mkdirs(); setReadable(true,false); setWritable(true,false); setExecutable(true,false) }
  val guestTmp=File(runtime.rootfs,"tmp").apply { mkdirs(); setReadable(true,false); setWritable(true,false); setExecutable(true,false) }
  val command=listOf(runtime.proot.absolutePath,"-0","-r",runtime.rootfs.absolutePath,
   "-b","/dev","-b","/proc","-b","/sys","-b","${tmp.absolutePath}:/tmp","-b","${context.filesDir.absolutePath}:/host",
   "-w",guest,"/bin/sh","$guest/.nullarchhost-run.sh")
  val logs=File(context.filesDir,"logs").apply { mkdirs() }
  File(logs,"project_$id.log").writeText("[NullarcHost] launch\n")
  return ProcessBuilder(command).directory(context.filesDir).redirectErrorStream(true).apply {
   environment()["PROOT_LOADER"]=runtime.prootLoader.absolutePath
   environment()["PROOT_NO_SECCOMP"]="1"
   environment()["PROOT_TMP_DIR"]=tmp.absolutePath
   environment()["TMPDIR"]="/tmp"
   environment()["TMP"]="/tmp"
   environment()["TEMP"]="/tmp"
  }.start()
 }
 fun log(id:Long)=File(context.filesDir,"logs/project_$id.log")
 private fun quote(s:String)="'" + s.replace("'","'\\''") + "'"
 companion object {
  private val processes=ConcurrentHashMap<Long,Process>()
  fun put(id:Long,p:Process) { processes.put(id,p)?.destroy() }
  fun get(id:Long)=processes[id]
  fun remove(id:Long) { processes.remove(id) }
  fun activeCount()=processes.size
 }
}