package dev.nullarch.host.deploy
import org.json.JSONObject
class ProjectAnalyzer(private val llm:LocalLlmEngine=NativeLlamaCppBridge()) {
 fun analyze(snapshot:RepositorySnapshot,repositoryUrl:String,category:String,projectName:String):DeploymentConfig {
  val files=snapshot.textFiles
  val packageJson=files.entries.firstOrNull { it.key.substringAfterLast('/')=="package.json" }?.value
  val requirements=files.entries.firstOrNull { it.key.substringAfterLast('/')=="requirements.txt" }?.value.orEmpty()
  val pyproject=files.entries.firstOrNull { it.key.substringAfterLast('/')=="pyproject.toml" }?.value.orEmpty()
  val dockerfile=files.entries.firstOrNull { it.key.substringAfterLast('/')=="Dockerfile" }?.value.orEmpty()
  val envFile=files.entries.firstOrNull { it.key.substringAfterLast('/') in setOf(".env.example",".env.sample") }?.value.orEmpty()
  val packageData=packageJson?.let { runCatching { JSONObject(it) }.getOrNull() }
  val scripts=packageData?.optJSONObject("scripts")
  val dependencies=buildSet {
   packageData?.optJSONObject("dependencies")?.keys()?.forEach { add(it) }
   packageData?.optJSONObject("devDependencies")?.keys()?.forEach { add(it) }
  }
  val pythonDetected=requirements.isNotBlank() || pyproject.isNotBlank() ||
   files.keys.any { it.substringAfterLast('/') in setOf("main.py","app.py","bot.py","server.py") }
  val htmlDetected=files.keys.any { it.substringAfterLast('/')=="index.html" }
  val notes=mutableListOf<String>()
  val stack:String
  val build:String
  val start:String
  val port:Int
  when {
   dockerfile.isNotBlank() -> {
    stack="Docker"; build="docker build -t nullarch-project ."; start="docker run -p 8080:8080 nullarch-project"
    port=Regex("(?im)^\\s*EXPOSE\\s+(\\d+)").find(dockerfile)?.groupValues?.get(1)?.toIntOrNull() ?: 8080
    notes += "Обнаружен Dockerfile. Docker runtime не входит в PRoot и не будет запускаться на этой стадии."
   }
   packageData!=null -> {
    val startScript=scripts?.optString("start").orEmpty()
    val buildScript=scripts?.optString("build").orEmpty()
    val frontend=dependencies.any { it in setOf("vite","next","react-scripts","nuxt","astro") }
    stack=when {
     "telegraf" in dependencies || "node-telegram-bot-api" in dependencies -> "Node.js · Telegram Bot"
     "express" in dependencies || "fastify" in dependencies || "koa" in dependencies -> "Node.js · Backend API"
     frontend -> "Node.js · Web App"
     else -> "Node.js"
    }
    build=if(buildScript.isNotBlank()) "npm install && npm run build" else "npm install"
    start=when {
     startScript.isNotBlank() -> "npm start"
     files.keys.any { it.substringAfterLast('/')=="index.js" } -> "node index.js"
     files.keys.any { it.substringAfterLast('/')=="server.js" } -> "node server.js"
     else -> "npm start"
    }
    port=inferPort(files) ?: if(frontend) 3000 else 8080
    if(startScript.isBlank() && files.keys.none { it.substringAfterLast('/') in setOf("index.js","server.js") }) {
     notes += "В package.json не обнаружен scripts.start. Проверьте команду запуска."
    }
    notes += "Пакет: ${packageData.optString("name").ifBlank { projectName }}"
   }
   pythonDetected -> {
    stack=when {
     requirements.contains("aiogram") || requirements.contains("python-telegram-bot") || requirements.contains("pyTelegramBotAPI",true) -> "Python · Telegram Bot"
     requirements.contains("fastapi",true) || pyproject.contains("fastapi",true) -> "Python · FastAPI"
     requirements.contains("flask",true) || pyproject.contains("flask",true) -> "Python · Flask"
     else -> "Python"
    }
    build=if(requirements.isNotBlank()) "python3 -m pip install -r requirements.txt" else "python3 -m pip install ."
    start=when {
     requirements.contains("uvicorn",true) || pyproject.contains("uvicorn",true) -> "uvicorn app:app --host 0.0.0.0 --port 8080"
     files.keys.any { it.substringAfterLast('/')=="bot.py" } -> "python3 bot.py"
     files.keys.any { it.substringAfterLast('/')=="app.py" } -> "python3 app.py"
     files.keys.any { it.substringAfterLast('/')=="main.py" } -> "python3 main.py"
     files.keys.any { it.substringAfterLast('/')=="server.py" } -> "python3 server.py"
     else -> "python3 main.py"
    }
    port=inferPort(files) ?: 8080
   }
   htmlDetected -> {
    stack="Static Web"; build="No build step"
    start="python3 -m http.server 8080 --bind 0.0.0.0"; port=8080
    notes += "Обнаружен статический index.html."
   }
   else -> {
    stack="Unknown"; build=""; start=""; port=8080
    notes += "Стек не распознан. Команды подготовки и запуска нужно задать вручную."
   }
  }
  val env=parseEnv(envFile)
  val summary=buildString {
   appendLine("Repository: ${snapshot.owner}/${snapshot.repository}")
   appendLine("Category: $category")
   appendLine("Stack: $stack")
   appendLine("Files: ${files.keys.take(100).joinToString()}")
   appendLine("Build: $build")
   appendLine("Start: $start")
   appendLine("Environment keys: ${env.joinToString { it.name }}")
  }
  val advice=if(llm.isAvailable) llm.analyze(summary).orEmpty() else ""
  if(!llm.isAvailable) notes += "JNI-мост llama.cpp подготовлен; нативная библиотека и GGUF-модель пока не встроены."
  if(advice.isNotBlank()) notes += "Ответ локальной модели: $advice"
  return DeploymentConfig(
   projectName=projectName,repositoryUrl=repositoryUrl,category=category,detectedStack=stack,
   buildCommand=build,startCommand=start,port=port,env=env,
   detectedFiles=files.keys.filter { it.substringAfterLast('/') in setOf("package.json","requirements.txt","pyproject.toml","Dockerfile",".env.example",".env.sample") }.take(30),
   localPath=snapshot.directory.absolutePath,aiAdvice=notes.joinToString("\n")
  )
 }
 private fun parseEnv(content:String):List<EnvVariable> = content.lineSequence().map(String::trim)
  .filter { it.isNotBlank() && !it.startsWith("#") && '=' in it }
  .mapNotNull { line ->
   val key=line.substringBefore('=').trim()
   if(!key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) null else {
    val value=line.substringAfter('=').trim().removeSurrounding("\"").removeSurrounding("'")
    EnvVariable(key,value,value.isBlank() || value.contains("your_",true) || value.contains("change_me",true))
   }
  }.distinctBy { it.name }.toList()
 private fun inferPort(files:Map<String,String>):Int? {
  val source=files.values.joinToString("\n")
  val patterns=listOf(
   Regex("""(?i)(?:PORT|port)\s*[:=]\s*["']?(\d{2,5})"""),
   Regex("""(?i)listen\s*\(\s*(\d{2,5})"""),
   Regex("""(?i)--port\s+(\d{2,5})""")
  )
  return patterns.firstNotNullOfOrNull { regex ->
   regex.find(source)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
  }
 }
}
