package com.natam.construtortsjs

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

fun safeName(n: String): String {
    val s = n.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
    return when {
        s.isBlank() -> "programa.ts"
        s.endsWith(".ts") || s.endsWith(".js") || s.endsWith(".tsx") || s.endsWith(".jsx") || s.endsWith(".mjs") -> s
        else -> "$s.ts"
    }
}
fun exeName(n: String) = safeName(n).substringBeforeLast('.').ifBlank { "programa" }

// Destinos do bun build --compile --target. PHONE = sem --target (roda
// neste celular); os de PC sao x64 Linux/Windows e arm64 macOS (Apple Silicon).
enum class CompileTarget(val id: String, val bunTarget: String?, val suffix: String) {
    PHONE("phone", null, ""),
    LINUX("linux", "bun-linux-x64", "-linux-x64"),
    WINDOWS("windows", "bun-windows-x64", "-windows-x64.exe"),
    MAC("mac", "bun-darwin-arm64", "-macos-arm64"),
    ALL_PC("all", null, "")
}
fun outputName(base: String, t: CompileTarget) = base + t.suffix
fun targetsFor(t: CompileTarget): List<CompileTarget> =
    if (t == CompileTarget.ALL_PC) listOf(CompileTarget.LINUX, CompileTarget.WINDOWS, CompileTarget.MAC) else listOf(t)
fun compileCommand(source: String, base: String, t: CompileTarget): String {
    val parts = targetsFor(t).map { one ->
        val targetArg = one.bunTarget?.let { " --target=$it" } ?: ""
        "bun build $source --compile$targetArg --outfile ${outputName(base, one)}"
    }
    return if (parts.size == 1) {
        parts[0] + " && ls -lh ${outputName(base, t)} && echo EXECUTAVEL_PRONTO:${outputName(base, t)}"
    } else {
        // Tenta os tres mesmo se um falhar; saida final reflete falhas.
        val tries = parts.joinToString("; ") { "$it || falhas=\$((falhas+1))" }
        "falhas=0; $tries; ls -lh ${targetsFor(t).joinToString(" ") { outputName(base, it) }} 2>/dev/null; echo EXECUTAVEIS_PRONTOS:${targetsFor(t).joinToString(",") { outputName(base, it) }}; echo FALHAS:\$falhas; test \$falhas -eq 0"
    }
}
// Arquivos exportaveis do programa atual que existem na pasta de projetos.
fun exportableFiles(dir: File, base: String): List<File> =
    listOf(CompileTarget.PHONE, CompileTarget.LINUX, CompileTarget.WINDOWS, CompileTarget.MAC)
        .map { File(dir, outputName(base, it)) }.filter { it.isFile && it.length() > 0 }

// Copia em fluxo (executavel tem ~87 MB) para Downloads/ConstrutorTSJS,
// visivel em qualquer gerenciador de arquivos. Apaga copia anterior de
// mesmo nome para nao acumular duplicatas gigantes.
fun exportToDownloads(ctx: Context, file: File): String {
    val folder = "ConstrutorTSJS"
    if (Build.VERSION.SDK_INT >= 29) {
        val rel = Environment.DIRECTORY_DOWNLOADS + "/" + folder
        try {
            ctx.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
                arrayOf(file.name, "$rel/")
            )
        } catch (_: Throwable) { }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, rel)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("MediaStore")
        try {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out, 1024 * 1024) }
            } ?: throw Exception("MediaStore")
            values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
        } catch (e: Throwable) {
            try { ctx.contentResolver.delete(uri, null, null) } catch (_: Throwable) { }
            throw e
        }
        return "Downloads/$folder/${file.name}"
    }
    @Suppress("DEPRECATION")
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), folder).apply { mkdirs() }
    val dest = File(dir, file.name)
    file.inputStream().use { input -> dest.outputStream().use { input.copyTo(it, 1024 * 1024) } }
    return "Downloads/$folder/${file.name}"
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val filesDir = ctx.filesDir
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("programa.ts") }
    var code by remember { mutableStateOf("const nome: string = \"Natan\";\nconsole.log(`Olá, ${'$'}{nome}! Bun funcionando.`);\n") }
    var output by remember { mutableStateOf(listOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    val prefs = remember { ctx.getSharedPreferences("construtor", Context.MODE_PRIVATE) }
    var target by remember { mutableStateOf(CompileTarget.entries.firstOrNull { it.id == prefs.getString("target", "phone") } ?: CompileTarget.PHONE) }
    var showTargets by remember { mutableStateOf(false) }
    var processRef by remember { mutableStateOf<Process?>(null) }
    val readyText = stringResource(R.string.status_ready)
    val installedText = stringResource(R.string.status_installed)
    val needInstall = stringResource(R.string.need_install)
    val runningText = stringResource(R.string.running)
    val installingText = stringResource(R.string.installing)
    LaunchedEffect(Unit) { status = if (Bootstrap.isInstalled(filesDir) && Bootstrap.bunInstalled(filesDir)) installedText else readyText }

    fun append(line: String) { output = (output + line).takeLast(2000) }

    fun runCommand(command: String, after: ((Int) -> Unit)? = null) {
        val missing = Bootstrap.missingComponent(filesDir)
        if (missing != null) { status = ctx.getString(R.string.env_incomplete, missing); return }
        busy = true; status = runningText
        scope.launch(Dispatchers.IO) {
            try {
                val pb = Bootstrap.commandProcess(filesDir, Bootstrap.VIRTUAL_HOME + "/projetos", command)
                val p = pb.start(); processRef = p
                p.inputStream.bufferedReader().forEachLine { line -> scope.launch(Dispatchers.Main) { append(line) } }
                val exit = p.waitFor()
                withContext(Dispatchers.Main) {
                    status = ctx.getString(R.string.done, exit); busy = false; processRef = null; after?.invoke(exit)
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { status = ctx.getString(R.string.error, e.message ?: e.toString()); busy = false }
            }
        }
    }

    fun saveCode(): File {
        val dir = File(Bootstrap.homeDir(filesDir), "projetos").apply { mkdirs() }
        val f = File(dir, safeName(fileName)); f.writeText(code); return f
    }

    fun exportExecutables(only: List<CompileTarget>? = null) {
        val dir = File(Bootstrap.homeDir(filesDir), "projetos")
        val files = exportableFiles(dir, exeName(fileName)).filter { f -> only == null || only.any { outputName(exeName(fileName), it) == f.name } }
        if (files.isEmpty()) { status = ctx.getString(R.string.export_none, exeName(fileName)); return }
        busy = true; status = ctx.getString(R.string.exporting, files.size)
        scope.launch(Dispatchers.IO) {
            try {
                val done = files.map { f -> exportToDownloads(ctx, f) to f.length() / (1024 * 1024) }
                withContext(Dispatchers.Main) {
                    done.forEach { (path, mb) -> append(ctx.getString(R.string.exported_line, path, mb)) }
                    busy = false
                    status = ctx.getString(R.string.exported, done.joinToString(", ") { it.first })
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { busy = false; status = ctx.getString(R.string.error, e.message ?: e.toString()) }
            }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            try {
                var name = "importado.ts"
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (c.moveToFirst() && i >= 0) name = c.getString(i) ?: name
                }
                val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                withContext(Dispatchers.Main) {
                    fileName = safeName(name); code = text
                    status = ctx.getString(R.string.imported, fileName)
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { status = ctx.getString(R.string.error, e.message ?: "") }
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(stringResource(R.string.title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() }) }
        item { Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        item {
            Button(onClick = {
                busy = true; status = installingText; output = emptyList()
                scope.launch(Dispatchers.IO) {
                    try {
                        // Sempre instala de novo ao tocar: é o caminho de
                        // reparo de um ambiente incompleto (preserva home/projetos).
                        Bootstrap.install(filesDir) { m ->
                            scope.launch(Dispatchers.Main) { status = "Status: $m"; append(m) }
                        }
                        withContext(Dispatchers.Main) { busy = false }
                        // pkg install bun; fallback nodejs+deno message honest in output
                        runCommand("echo AMBIENTE_OK && pwd && mkdir -p ~/projetos && pkg update -y && pkg install -y bun && bun --version") {
                            if (Bootstrap.bunInstalled(filesDir)) status = installedText
                        }
                    } catch (e: Throwable) {
                        withContext(Dispatchers.Main) { status = ctx.getString(R.string.error, e.message ?: ""); busy = false }
                    }
                }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Text(stringResource(if (Bootstrap.isInstalled(filesDir)) R.string.reinstall else R.string.install))
            }
        }
        item {
            OutlinedTextField(fileName, { fileName = it }, label = { Text(stringResource(R.string.filename)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
        }
        item {
            OutlinedTextField(code, { code = it }, label = { Text(stringResource(R.string.code)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp))
        }
        item {
            Button(onClick = { importer.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Text(stringResource(R.string.import_file))
            }
        }
        item {
            Button(onClick = {
                fileName = "exemplo.ts"
                code = "type Pessoa = { nome: string; idade: number };\nconst p: Pessoa = { nome: \"Natan\", idade: 30 };\nfor (let i = 1; i <= 3; i++) console.log(i, p.nome, p.idade);\nconsole.log(\"Bun\", Bun.version);\n"
                status = ctx.getString(R.string.imported, fileName)
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(R.string.example)) }
        }
        item {
            Button(onClick = { val f = saveCode(); status = ctx.getString(R.string.saved, f.name) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(R.string.save)) }
        }
        item {
            Button(onClick = { saveCode(); output = emptyList(); runCommand("bun run ${safeName(fileName)}") },
                enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(R.string.run)) }
        }
        item {
            val targetLabel = stringResource(when (target) {
                CompileTarget.PHONE -> R.string.target_phone
                CompileTarget.LINUX -> R.string.target_linux
                CompileTarget.WINDOWS -> R.string.target_windows
                CompileTarget.MAC -> R.string.target_mac
                CompileTarget.ALL_PC -> R.string.target_all
            })
            Button(onClick = { showTargets = !showTargets },
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Text(stringResource(R.string.target_current, targetLabel))
            }
        }
        if (showTargets) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        CompileTarget.PHONE to R.string.target_phone,
                        CompileTarget.LINUX to R.string.target_linux,
                        CompileTarget.WINDOWS to R.string.target_windows,
                        CompileTarget.MAC to R.string.target_mac,
                        CompileTarget.ALL_PC to R.string.target_all
                    ).forEach { (one, labelRes) ->
                        Button(onClick = {
                            target = one; showTargets = false
                            prefs.edit().putString("target", one.id).apply()
                            status = ctx.getString(R.string.target_chosen, ctx.getString(labelRes))
                        }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                            Text((if (one == target) "✓ " else "") + stringResource(labelRes))
                        }
                    }
                }
            }
        }
        item {
            val targetLabel = stringResource(when (target) {
                CompileTarget.PHONE -> R.string.target_phone
                CompileTarget.LINUX -> R.string.target_linux
                CompileTarget.WINDOWS -> R.string.target_windows
                CompileTarget.MAC -> R.string.target_mac
                CompileTarget.ALL_PC -> R.string.target_all
            })
            Button(onClick = {
                saveCode(); output = emptyList()
                runCommand(compileCommand(safeName(fileName), exeName(fileName), target)) { exit ->
                    if (exit == 0) exportExecutables(targetsFor(target))
                }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Text(stringResource(R.string.compile_target, targetLabel))
            }
        }
        item {
            Button(onClick = { exportExecutables() }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Text(stringResource(R.string.export_exe, exeName(fileName)))
            }
        }
        item {
            Button(onClick = {
                saveCode(); output = emptyList()
                runCommand("bun build ${safeName(fileName)} --outdir dist && ls -lh dist")
            }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(R.string.bundle)) }
        }
        item {
            Button(onClick = { output = emptyList(); runCommand("./${exeName(fileName)}") },
                enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(R.string.run_exe)) }
        }
        item {
            Button(onClick = { processRef?.destroyForcibly(); busy = false; status = ctx.getString(R.string.done, -1) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) { Text(stringResource(R.string.stop)) }
        }
        item {
            Button(onClick = { output = emptyList() }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Text(stringResource(R.string.clear))
            }
        }
        item { Text(stringResource(R.string.output), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() }) }
        itemsIndexed(output) { i, line ->
            Text(stringResource(R.string.line, i + 1, line))
        }
        item {
            Button(onClick = { showAbout = !showAbout }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Text(stringResource(R.string.about))
            }
        }
        if (showAbout) item { Text(stringResource(R.string.about_text)) }
    }
}
