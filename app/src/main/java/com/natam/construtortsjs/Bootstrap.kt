package com.natam.construtortsjs

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Ambiente Termux de verdade dentro do nosso app.
 *
 * Os binários e pacotes oficiais do Termux têm o prefixo
 * /data/data/com.termux/files/usr gravado dentro deles. Como nosso pacote é
 * outro, usamos o PRoot para ligar (bind) a nossa pasta files nesse caminho
 * virtual. Assim bash, apt, pkg e os .deb funcionam sem modificação.
 */
object Bootstrap {
    fun msg(pt:String,es:String,en:String):String=when(java.util.Locale.getDefault().language){"es"->es;"pt"->pt;else->en}
    const val VIRTUAL_BASE = "/data/data/com.termux"
    const val VIRTUAL_USR = "$VIRTUAL_BASE/files/usr"
    const val VIRTUAL_HOME = "$VIRTUAL_BASE/files/home"

    // Bootstrap oficial aarch64, versão fixada, com SHA-256 conferido.
    private const val BOOTSTRAP_URL =
        "https://github.com/termux/termux-packages/releases/download/" +
            "bootstrap-2026.12.13-r1%2Bapt.android-7/bootstrap-aarch64.zip"
    private const val BOOTSTRAP_SHA256 =
        "0a8e54d74183e906585d81e00fb12366b0ded42deb1ff19d43ca3250cb5d1639"
    const val BOOTSTRAP_SIZE_MB = 33

    // PRoot e dependências, direto do repositório oficial do Termux.
    private val PROOT_DEBS = listOf(
        "https://packages.termux.dev/apt/termux-main/pool/main/p/proot/proot_5.1.107.105_aarch64.deb",
        "https://packages.termux.dev/apt/termux-main/pool/main/libt/libtalloc/libtalloc_2.6.0_aarch64.deb",
        "https://packages.termux.dev/apt/termux-main/pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb"
    )

    fun bunInstalled(filesDir: File)=File(usrDir(filesDir),"bin/bun").exists()
    fun usrDir(filesDir: File) = File(filesDir, "usr")
    fun rootfsDir(filesDir: File) = File(filesDir, "rootfs")
    fun loaderFile(filesDir: File) = File(usrDir(filesDir), "libexec/proot/loader")
    fun loader32File(filesDir: File) = File(usrDir(filesDir), "libexec/proot/loader32")

    // Pastas do Android que precisam existir dentro do convidado: o
    // interpretador do bash é /system/bin/linker64, que é link para
    // /apex/...; sem /apex e /linkerconfig o execve volta ENOENT
    // (mesma lista do termux-chroot oficial).
    val SYSTEM_BINDS = listOf(
        "/system", "/apex", "/vendor", "/product", "/odm", "/system_ext",
        "/linkerconfig", "/dev", "/proc", "/sys", "/storage"
    )
    fun homeDir(filesDir: File) = File(filesDir, "home")
    private fun marker(filesDir: File) = File(filesDir, ".bootstrap-ok")

    /**
     * Pasta real que corresponde a /data/data/com.termux no caminho virtual.
     * filesDir já termina em "/files"; ligar filesDir direto em
     * /data/data/com.termux fazia o caminho virtual
     * /data/data/com.termux/files/usr apontar para files/files/usr, que não
     * existe (era o erro "bash not found" da 1.0). O correto é ligar a pasta
     * pai de filesDir, para files/usr e files/home caírem no lugar certo.
     */
    fun appBaseDir(filesDir: File): File = filesDir.parentFile ?: filesDir

    /** Cria as pastas que o ambiente espera, inclusive home/projetos. */
    fun ensureDirs(filesDir: File) {
        File(homeDir(filesDir), "projetos").mkdirs()
        File(filesDir, "cache").mkdirs()
        File(filesDir, "tmp").mkdirs()
        if (usrDir(filesDir).exists()) File(usrDir(filesDir), "tmp").mkdirs()
        ensureRootfs(filesDir)
    }

    /**
     * Raiz do convidado dentro da nossa pasta, com os caminhos virtuais
     * já criados. Na 1.0/1.1 a raiz era o "/" real do Android e o bind
     * apontava para /data/data/com.termux, caminho que não existe no
     * aparelho (e /data/data é link para /data/user/0): o PRoot não
     * conseguia montar o bind e o execve do bash voltava ENOENT.
     * Com raiz própria, /data/data/com.termux e /data/user/0/com.termux
     * existem de verdade dentro do convidado.
     */
    fun ensureRootfs(filesDir: File) {
        val rootfs = rootfsDir(filesDir)
        File(rootfs, "data/data/com.termux").mkdirs()
        File(rootfs, "data/user/0/com.termux").mkdirs()
        File(rootfs, "tmp").mkdirs()
        SYSTEM_BINDS.forEach { File(rootfs, it.trimStart('/')).mkdirs() }
        listOf("usr", "bin", "etc", "lib", "home").forEach { File(rootfs, it).mkdirs() }
    }

    /** Nome do componente que falta, ou null se o ambiente está completo. */
    fun missingComponent(filesDir: File): String? {
        ensureDirs(filesDir)
        val bash = File(usrDir(filesDir), "bin/bash")
        val proot = File(usrDir(filesDir), "bin/proot")
        val loader = loaderFile(filesDir)
        if (bash.exists()) bash.setExecutable(true, false)
        if (proot.exists()) proot.setExecutable(true, false)
        if (loader.exists()) loader.setExecutable(true, false)
        if (loader32File(filesDir).exists()) loader32File(filesDir).setExecutable(true, false)
        return when {
            !bash.exists() -> "bash"
            !proot.exists() -> "proot"
            // Sem o loader o PRoot não executa nada: o caminho dele é
            // gravado no binário como /data/data/com.termux/.../loader.
            !loader.exists() -> "loader do PRoot"
            !File(usrDir(filesDir), "lib/libtalloc.so.2").exists() -> "libtalloc"
            !File(usrDir(filesDir), "lib/libandroid-shmem.so").exists() -> "libandroid-shmem"
            !marker(filesDir).exists() -> msg("instalação incompleta", "instalación incompleta", "incomplete install")
            else -> null
        }
    }

    fun isInstalled(filesDir: File): Boolean = missingComponent(filesDir) == null

    /** Baixa e instala o ambiente. onProgress recebe mensagens acessíveis. */
    fun install(filesDir: File, onProgress: (String) -> Unit) {
        val usr = usrDir(filesDir)
        ensureDirs(filesDir)
        // Reinstalar/reparar: apaga o marcador já no início, para uma
        // instalação interrompida nunca parecer completa. A pasta home
        // (com os projetos do usuário) é preservada; só usr é refeito.
        marker(filesDir).delete()

        val zipFile = File(filesDir, "bootstrap-aarch64.zip")
        onProgress(msg("Baixando o ambiente Linux, $BOOTSTRAP_SIZE_MB MB.","Descargando el entorno Linux, $BOOTSTRAP_SIZE_MB MB.","Downloading Linux environment, $BOOTSTRAP_SIZE_MB MB."))
        download(BOOTSTRAP_URL, zipFile) { pct ->
            onProgress(msg("Baixando: $pct por cento.","Descargando: $pct por ciento.","Downloading: $pct percent."))
        }

        onProgress(msg("Conferindo arquivo.","Comprobando archivo.","Checking file."))
        val sha = sha256(zipFile)
        check(sha == BOOTSTRAP_SHA256) {
            "O arquivo baixado não confere com o original do Termux. Tente de novo."
        }

        onProgress(msg("Descompactando ambiente, aguarde.","Descomprimiendo entorno, espera.","Extracting environment, please wait."))
        if (usr.exists()) usr.deleteRecursively()
        usr.mkdirs()
        extractBootstrapZip(zipFile, usr)
        zipFile.delete()

        onProgress(msg("Baixando PRoot.","Descargando PRoot.","Downloading PRoot."))
        for (url in PROOT_DEBS) {
            val deb = File(filesDir, url.substringAfterLast('/'))
            download(url, deb) { }
            extractDeb(deb, usr)
            deb.delete()
        }

        // Garante permissão de execução nos programas.
        listOf(File(usr, "bin"), File(usr, "libexec/proot")).forEach { dir ->
            dir.listFiles()?.forEach { it.setExecutable(true, false) }
        }
        ensureDirs(filesDir)
        File(usr, "tmp").mkdirs()
        // Só marca como instalado depois de conferir bash e proot no disco.
        val bash = File(usr, "bin/bash")
        val prootBin = File(usr, "bin/proot")
        check(bash.exists() && prootBin.exists() && loaderFile(filesDir).exists()) {
            msg(
                "Ambiente incompleto: bash ou proot não foi extraído. Toque em reinstalar ou reparar.",
                "Entorno incompleto: bash o proot no se extrajo. Toca en reinstalar o reparar.",
                "Incomplete environment: bash or proot was not extracted. Tap reinstall or repair."
            )
        }
        bash.setExecutable(true, false)
        prootBin.setExecutable(true, false)
        loaderFile(filesDir).setExecutable(true, false)
        if (loader32File(filesDir).exists()) loader32File(filesDir).setExecutable(true, false)
        marker(filesDir).writeText("bootstrap-2026.12.13-r1+apt.android-7\n")
        onProgress(msg("Ambiente Linux instalado.","Entorno Linux instalado.","Linux environment installed."))
    }

    private fun download(url: String, dest: File, onPercent: (Int) -> Unit) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 30000
        conn.readTimeout = 120000
        conn.instanceFollowRedirects = true
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            dest.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var lastPct = -10
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct >= lastPct + 10) {
                            lastPct = pct
                            onPercent(pct)
                        }
                    }
                }
            }
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractBootstrapZip(zipFile: File, usr: File) {
        var symlinksText: String? = null
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (name == "SYMLINKS.txt") {
                    symlinksText = zip.getInputStream(entry).bufferedReader().readText()
                    continue
                }
                val out = File(usr, name)
                // Proteção contra caminho fora da pasta.
                check(out.canonicalPath.startsWith(usr.canonicalPath)) { "Caminho inválido no bootstrap: $name" }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                    val mode = entry.unixMode
                    if (mode != 0 && (mode and 0b001001001) != 0) out.setExecutable(true, false)
                    out.setReadable(true, false)
                    out.setWritable(true, true)
                }
            }
        }
        // SYMLINKS.txt: cada linha é "alvo←./caminho/do/link"
        symlinksText?.lines()?.forEach { line ->
            val parts = line.split("←")
            if (parts.size != 2) return@forEach
            val target = parts[0].trim()
            val linkPath = parts[1].trim().removePrefix("./")
            if (target.isEmpty() || linkPath.isEmpty()) return@forEach
            val link = File(usr, linkPath)
            link.parentFile?.mkdirs()
            if (link.exists() || java.nio.file.Files.isSymbolicLink(link.toPath())) link.delete()
            try {
                Os.symlink(target, link.absolutePath)
            } catch (_: Exception) {
                // Link que falhar não impede o ambiente de funcionar.
            }
        }
    }

    private fun isSymlink(file: File): Boolean =
        try {
            file.canonicalPath != file.absolutePath &&
                File(file.parentFile, file.name).exists().not()
        } catch (_: Exception) {
            false
        }

    /** Extrai o data.tar.xz de um .deb do Termux para dentro do usr. */
    private fun extractDeb(deb: File, usr: File) {
        val bytes = deb.readBytes()
        check(bytes.copyOfRange(0, 8).decodeToString() == "!<arch>\n") { "Arquivo .deb inválido" }
        var offset = 8
        var dataTar: ByteArray? = null
        while (offset + 60 <= bytes.size) {
            val header = bytes.copyOfRange(offset, offset + 60).decodeToString()
            val name = header.substring(0, 16).trim()
            val size = header.substring(48, 58).trim().toInt()
            val contentStart = offset + 60
            if (name.startsWith("data.tar")) {
                dataTar = bytes.copyOfRange(contentStart, contentStart + size)
                break
            }
            offset = contentStart + size + (size % 2)
        }
        val tarBytes = dataTar ?: error("data.tar não encontrado no .deb")
        val prefix = "./data/data/com.termux/files/usr/"
        TarArchiveInputStream(XZInputStream(tarBytes.inputStream())).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val name = entry.name
                if (name.startsWith(prefix) && name.length > prefix.length) {
                    val rel = name.removePrefix(prefix)
                    val out = File(usr, rel)
                    check(out.canonicalPath.startsWith(usr.canonicalPath)) { "Caminho inválido no .deb: $name" }
                    when {
                        entry.isDirectory -> out.mkdirs()
                        entry.isSymbolicLink -> {
                            out.parentFile?.mkdirs()
                            if (out.exists() || java.nio.file.Files.isSymbolicLink(out.toPath())) out.delete()
                            try {
                                Os.symlink(entry.linkName, out.absolutePath)
                            } catch (_: Exception) {
                            }
                        }
                        else -> {
                            out.parentFile?.mkdirs()
                            out.outputStream().use { output -> tar.copyTo(output) }
                            if ((entry.mode and 0b001001001) != 0) out.setExecutable(true, false)
                            out.setReadable(true, false)
                            out.setWritable(true, true)
                        }
                    }
                }
                entry = tar.nextEntry
            }
        }
    }

    /**
     * Monta o processo que roda um comando dentro do ambiente, via PRoot.
     * workDirVirtual é um caminho virtual, ex.: /data/data/com.termux/files/home
     */
    fun commandProcess(filesDir: File, workDirVirtual: String, command: String): ProcessBuilder {
        ensureDirs(filesDir)
        virtualToReal(filesDir, workDirVirtual).mkdirs()
        val missing = missingComponent(filesDir)
        check(missing == null) {
            msg(
                "Ambiente incompleto, falta $missing. Toque em reinstalar ou reparar o ambiente.",
                "Entorno incompleto, falta $missing. Toca en reinstalar o reparar el entorno.",
                "Incomplete environment, missing $missing. Tap reinstall or repair the environment."
            )
        }
        val usr = usrDir(filesDir)
        val pb = ProcessBuilder(prootArgs(filesDir, workDirVirtual, command))
        pb.directory(homeDir(filesDir).apply { mkdirs() })
        pb.redirectErrorStream(true)
        val env = pb.environment()
        // O PRoot em si precisa achar as bibliotecas dele no caminho real.
        env["LD_LIBRARY_PATH"] = File(usr, "lib").absolutePath
        env.remove("LD_PRELOAD")
        // O binário do PRoot do Termux tem o loader gravado como
        // /data/data/com.termux/files/usr/libexec/proot/loader. Fora do
        // Termux esse caminho real não existe e o execve do bash volta
        // ENOENT ("the loader was not found"). Apontar para o loader
        // real, dentro do nosso aplicativo.
        env["PROOT_LOADER"] = loaderFile(filesDir).absolutePath
        env["PROOT_LOADER_32"] = loader32File(filesDir).absolutePath
        env["PROOT_IGNORE_MISSING_BINDINGS"] = "1"
        env["PROOT_TMP_DIR"] = File(filesDir, "tmp").apply { mkdirs() }.absolutePath
        env["HOME"] = homeDir(filesDir).absolutePath
        env["PATH"] = "$VIRTUAL_USR/bin:/system/bin:/system/xbin"
        env["TERM"] = "dumb"
        return pb
    }

    /** Argumentos do PRoot: raiz própria, binds virtuais e de sistema. */
    fun prootArgs(
        filesDir: File,
        workDirVirtual: String,
        command: String,
        hostExists: (String) -> Boolean = { File(it).exists() }
    ): List<String> {
        val usr = usrDir(filesDir)
        val prelude = """
            export HOME=$VIRTUAL_HOME
            export PREFIX=$VIRTUAL_USR
            export PATH=$VIRTUAL_USR/bin:/system/bin:/system/xbin
            export TMPDIR=$VIRTUAL_USR/tmp
            export TERM=dumb
            export LANG=C.UTF-8
            unset LD_LIBRARY_PATH
            if [ -f $VIRTUAL_USR/lib/libtermux-exec-ld-preload.so ]; then
              export LD_PRELOAD=$VIRTUAL_USR/lib/libtermux-exec-ld-preload.so
            fi
            cd "$workDirVirtual" 2>/dev/null || cd $VIRTUAL_HOME
        """.trimIndent()
        val args = mutableListOf(
            File(usr, "bin/proot").absolutePath,
            "--kill-on-exit",
            "--link2symlink",
            "-r", rootfsDir(filesDir).absolutePath,
            "-b", "${appBaseDir(filesDir).absolutePath}:$VIRTUAL_BASE",
            "-b", "${appBaseDir(filesDir).absolutePath}:/data/user/0/com.termux",
            "-b", "${usr.absolutePath}:/usr",
            "-b", "${File(usr, "bin").absolutePath}:/bin",
            "-b", "${File(usr, "etc").absolutePath}:/etc"
        )
        SYSTEM_BINDS.filter(hostExists).forEach { args += listOf("-b", "$it:$it") }
        if (hostExists("/property_contexts")) args += listOf("-b", "/property_contexts:/property_contexts")
        args += listOf("-w", workDirVirtual, "$VIRTUAL_USR/bin/bash", "-c", prelude + "\n" + command)
        return args
    }

    /** Converte caminho virtual (/data/data/com.termux/...) para o real. */
    fun virtualToReal(filesDir: File, virtual: String): File =
        if (virtual.startsWith(VIRTUAL_BASE)) {
            File(appBaseDir(filesDir), virtual.removePrefix(VIRTUAL_BASE).trimStart('/'))
        } else {
            File(virtual)
        }
}
