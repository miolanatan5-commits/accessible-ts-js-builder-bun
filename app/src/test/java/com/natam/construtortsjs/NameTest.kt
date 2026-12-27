package com.natam.construtortsjs
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
class NameTest {
 @Test fun names(){ assertEquals("programa.ts",safeName("")); assertEquals("a.ts",safeName("a")); assertEquals("b.js",safeName("b.js")); assertEquals("programa",exeName("programa.ts")) }
 // Regressão 1.0: o bind duplicava "files" e o bash virtual não existia.
 @Test fun virtualPathsDoNotDuplicateFiles(){
   val filesDir=File("/data/data/com.natam.construtortsjs/files")
   assertEquals("/data/data/com.natam.construtortsjs/files/usr/bin/bash",
     Bootstrap.virtualToReal(filesDir,"/data/data/com.termux/files/usr/bin/bash").path)
   assertEquals("/data/data/com.natam.construtortsjs/files/home/projetos",
     Bootstrap.virtualToReal(filesDir,"/data/data/com.termux/files/home/projetos").path)
   assertEquals("/data/data/com.natam.construtortsjs", Bootstrap.appBaseDir(filesDir).path)
 }
}
// Regressão 1.1: execve do bash ENOENT. Simula o layout real do aparelho
// (files/usr, files/home) e confere raiz própria, binds e loader real.
class BootstrapLayoutTest {
 @org.junit.Test fun prootUsesOwnedRootfsAndRealLoader(){
   val base=java.nio.file.Files.createTempDirectory("construtor").toFile()
   val filesDir=java.io.File(base,"com.natam.construtortsjs/files").apply{mkdirs()}
   listOf("usr/bin/bash","usr/bin/proot","usr/libexec/proot/loader","usr/libexec/proot/loader32",
     "usr/lib/libtalloc.so.2","usr/lib/libandroid-shmem.so").forEach{ rel->
     java.io.File(filesDir,rel).apply{parentFile?.mkdirs(); writeText("x")} }
   java.io.File(filesDir,".bootstrap-ok").writeText("ok")
   org.junit.Assert.assertEquals(null, Bootstrap.missingComponent(filesDir))
   // rootfs criado com os caminhos virtuais dentro
   org.junit.Assert.assertTrue(java.io.File(filesDir,"rootfs/data/data/com.termux").isDirectory)
   org.junit.Assert.assertTrue(java.io.File(filesDir,"rootfs/data/user/0/com.termux").isDirectory)
   org.junit.Assert.assertTrue(java.io.File(filesDir,"rootfs/apex").isDirectory)
   val args=Bootstrap.prootArgs(filesDir,"/data/data/com.termux/files/home/projetos","echo oi"){true}
   org.junit.Assert.assertTrue(args.containsAll(listOf("-r",java.io.File(filesDir,"rootfs").absolutePath)))
   org.junit.Assert.assertTrue(args.any{it.endsWith(":/data/data/com.termux")})
   org.junit.Assert.assertTrue(args.any{it.endsWith(":/data/user/0/com.termux")})
   org.junit.Assert.assertTrue(args.containsAll(listOf("-b","/apex:/apex","-b","/system:/system","-b","/linkerconfig:/linkerconfig")))
   org.junit.Assert.assertEquals("/data/data/com.termux/files/usr/bin/bash",args[args.size-3])
   val pb=Bootstrap.commandProcess(filesDir,"/data/data/com.termux/files/home/projetos","echo oi")
   org.junit.Assert.assertEquals(java.io.File(filesDir,"usr/libexec/proot/loader").absolutePath,pb.environment()["PROOT_LOADER"])
   org.junit.Assert.assertEquals(java.io.File(filesDir,"usr/libexec/proot/loader32").absolutePath,pb.environment()["PROOT_LOADER_32"])
   org.junit.Assert.assertEquals(null,pb.environment()["LD_PRELOAD"])
 }
 @org.junit.Test fun missingLoaderIsReported(){
   val base=java.nio.file.Files.createTempDirectory("construtor2").toFile()
   val filesDir=java.io.File(base,"files").apply{mkdirs()}
   listOf("usr/bin/bash","usr/bin/proot").forEach{ rel->
     java.io.File(filesDir,rel).apply{parentFile?.mkdirs(); writeText("x")} }
   org.junit.Assert.assertEquals("loader do PRoot",Bootstrap.missingComponent(filesDir))
 }
}

class TargetTest {
 @org.junit.Test fun targetsAndNames(){
   org.junit.Assert.assertEquals("exemplo", outputName("exemplo", CompileTarget.PHONE))
   org.junit.Assert.assertEquals("exemplo-linux-x64", outputName("exemplo", CompileTarget.LINUX))
   org.junit.Assert.assertEquals("exemplo-windows-x64.exe", outputName("exemplo", CompileTarget.WINDOWS))
   org.junit.Assert.assertEquals("exemplo-macos-arm64", outputName("exemplo", CompileTarget.MAC))
   org.junit.Assert.assertEquals(3, targetsFor(CompileTarget.ALL_PC).size)
   val win = compileCommand("exemplo.ts","exemplo",CompileTarget.WINDOWS)
   org.junit.Assert.assertTrue(win.contains("--target=bun-windows-x64"))
   org.junit.Assert.assertTrue(win.contains("--outfile exemplo-windows-x64.exe"))
   val all = compileCommand("exemplo.ts","exemplo",CompileTarget.ALL_PC)
   org.junit.Assert.assertTrue(all.contains("bun-linux-x64") && all.contains("bun-windows-x64") && all.contains("bun-darwin-arm64"))
   val phone = compileCommand("exemplo.ts","exemplo",CompileTarget.PHONE)
   org.junit.Assert.assertFalse(phone.contains("--target="))
 }
 @org.junit.Test fun exportableOnlyExisting(){
   val dir = java.nio.file.Files.createTempDirectory("exe").toFile()
   java.io.File(dir,"exemplo-windows-x64.exe").writeText("x")
   java.io.File(dir,"exemplo-linux-x64").writeText("")
   val found = exportableFiles(dir,"exemplo").map { it.name }
   org.junit.Assert.assertEquals(listOf("exemplo-windows-x64.exe"), found)
 }
}
