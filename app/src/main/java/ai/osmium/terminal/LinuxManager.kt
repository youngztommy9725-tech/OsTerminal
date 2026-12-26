package ai.osmium.terminal

import android.content.Context
import android.os.Build
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class LaunchSpec(
    val executable: String,
    val cwd: String,
    val args: Array<String>,
    val env: Array<String>
)

class LinuxManager(private val context: Context) {

    val binDir: File = File(context.filesDir, "bin").apply { mkdirs() }
    val tmpDir: File = File(context.filesDir, "tmp").apply { mkdirs() }
    val distrosDir: File = File(context.filesDir, "distros").apply { mkdirs() }
    val homeDir: File = File(context.filesDir, "home").apply { mkdirs() }

    val prootBin: File get() = File(binDir, "proot")
    val prootLoader: File get() = File(binDir, "loader")
    val prootLoader32: File get() = File(binDir, "loader-m32")

    fun distroRoot(id: String): File = File(distrosDir, id)

    fun isProotReady(): Boolean = prootBin.isFile && prootBin.canExecute() && prootLoader.isFile

    fun isDistroInstalled(id: String): Boolean {
        val root = distroRoot(id)
        return File(root, "etc").isDirectory && (File(root, "bin/sh").exists() || File(root, "usr/bin/env").exists())
    }

    fun isArm64(): Boolean = Build.SUPPORTED_ABIS.any { it.contains("arm64") }

    suspend fun ensureProot(onProgress: (String) -> Unit) = withContext(Dispatchers.IO) {
        if (isProotReady()) return@withContext
        if (!isArm64()) {
            throw IllegalStateException("Thiết bị hiện tại chưa hỗ trợ arm64-v8a cho PRoot.")
        }
        onProgress("Đang tải PRoot (arm64)...")
        val zipFile = File(tmpDir, "proot-aarch64.zip")
        downloadFile(DistroCatalog.PROOT_ARM64_ZIP, zipFile) { pct ->
            onProgress("Đang tải PRoot: $pct%")
        }
        onProgress("Đang giải nén PRoot...")
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = File(entry.name).name
                    val out = File(binDir, name)
                    FileOutputStream(out).use { fos -> zis.copyTo(fos) }
                    out.setExecutable(true, false)
                    out.setReadable(true, false)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        zipFile.delete()
        if (!isProotReady()) {
            throw IllegalStateException("Cài đặt PRoot thất bại: thiếu binary thực thi.")
        }
    }

    suspend fun installDistro(
        distro: LinuxDistro,
        onProgress: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        ensureProot(onProgress)
        val root = distroRoot(distro.id)
        if (root.exists()) root.deleteRecursively()
        root.mkdirs()

        val archive = File(tmpDir, "${distro.id}-rootfs.tar.gz")
        onProgress("Đang tải ${distro.name} (~${distro.approxSizeMb} MB)...")
        downloadFile(distro.rootfsUrl, archive) { pct ->
            onProgress("Đang tải ${distro.name}: $pct%")
        }

        onProgress("Đang giải nén rootfs ${distro.name}...")
        extractTarGz(archive, root) { count ->
            if (count % 250 == 0) onProgress("Đang giải nén ${distro.name}: $count tệp...")
        }
        archive.delete()

        configureRootfs(root, distro)
        onProgress("Hoàn tất cài đặt ${distro.name}.")
    }

    suspend fun removeDistro(id: String) = withContext(Dispatchers.IO) {
        distroRoot(id).deleteRecursively()
    }

    fun buildAndroidShellSpec(): LaunchSpec {
        val env = arrayOf(
            "HOME=${homeDir.absolutePath}",
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "TMPDIR=${tmpDir.absolutePath}",
            "PATH=${binDir.absolutePath}:/system/bin:/system/xbin:/vendor/bin",
            "PS1=\\[\\033[1;36m\\]os-android\\[\\033[0m\\]:\\[\\033[1;32m\\]\\w\\[\\033[0m\\]\\$ "
        )
        return LaunchSpec(
            executable = "/system/bin/sh",
            cwd = homeDir.absolutePath,
            args = arrayOf("sh", "-l"),
            env = env
        )
    }

    fun buildDistroLaunchSpec(distro: LinuxDistro): LaunchSpec {
        val root = distroRoot(distro.id)
        val args = mutableListOf(
            "proot",
            "--link2symlink",
            "-0",
            "-r", root.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${tmpDir.absolutePath}:/tmp"
        )
        val sdcard = File("/sdcard")
        if (sdcard.exists()) {
            args += listOf("-b", "/sdcard:/sdcard")
        }
        args += listOf(
            "-w", "/root",
            "/usr/bin/env", "-i",
            "HOME=/root",
            "USER=root",
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            distro.shellPath, "--login"
        )

        val env = arrayOf(
            "HOME=${homeDir.absolutePath}",
            "TERM=xterm-256color",
            "PROOT_TMP_DIR=${tmpDir.absolutePath}",
            "PROOT_LOADER=${prootLoader.absolutePath}",
            "PROOT_LOADER_32=${prootLoader32.absolutePath}",
            "PROOT_NO_SECCOMP=1",
            "PATH=${binDir.absolutePath}:/system/bin:/system/xbin"
        )
        return LaunchSpec(
            executable = prootBin.absolutePath,
            cwd = homeDir.absolutePath,
            args = args.toTypedArray(),
            env = env
        )
    }

    private fun configureRootfs(root: File, distro: LinuxDistro) {
        val etc = File(root, "etc").apply { mkdirs() }
        File(etc, "resolv.conf").apply {
            if (exists()) delete()
            writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        }
        File(etc, "hosts").writeText("127.0.0.1 localhost osterminal\n::1 localhost\n")
        File(root, "sdcard").mkdirs()
        File(root, "tmp").mkdirs()
        val rootHome = File(root, "root").apply { mkdirs() }
        val profileText = """
            export TERM=xterm-256color
            export LANG=C.UTF-8
            export DISPLAY=:1
            export PS1='\[\033[1;36m\]root@osterminal-${distro.id}\[\033[0m\]:\[\033[1;32m\]\w\[\033[0m\]# '
            alias ll='ls -la --color=auto'
        """.trimIndent() + "\n"
        File(rootHome, ".bashrc").writeText(profileText)
        File(rootHome, ".profile").writeText(profileText)

        // Built-in XFCE4 + TigerVNC helper commands for apt-based distros (Ubuntu)
        if (distro.supportsAptGui) {
            val localBin = File(root, "usr/local/bin").apply { mkdirs() }
            writeExecScript(
                File(localBin, "osmi-gui-install"),
                """
                #!/bin/bash
                set -e
                export DEBIAN_FRONTEND=noninteractive
                apt-get update
                apt-get install -y --no-install-recommends xfce4 xfce4-terminal dbus-x11 tigervnc-standalone-server
                mkdir -p /root/.vnc
                cat > /root/.vnc/xstartup <<'EOF'
                #!/bin/sh
                unset SESSION_MANAGER
                unset DBUS_SESSION_BUS_ADDRESS
                exec startxfce4
                EOF
                chmod +x /root/.vnc/xstartup
                echo "[OK] XFCE4 + VNC ready. Run: osmi-vnc-start"
                """.trimIndent() + "\n"
            )
            writeExecScript(
                File(localBin, "osmi-vnc-start"),
                """
                #!/bin/bash
                set -e
                vncserver -kill :1 >/dev/null 2>&1 || true
                vncserver :1 -geometry 1280x720 -depth 24 -localhost yes -SecurityTypes None
                echo "[OK] VNC Desktop running at 127.0.0.1:5901 (connect with AVNC / RealVNC)"
                """.trimIndent() + "\n"
            )
            writeExecScript(
                File(localBin, "osmi-vnc-stop"),
                """
                #!/bin/bash
                vncserver -kill :1 && echo "[OK] VNC :1 stopped."
                """.trimIndent() + "\n"
            )
        }
    }

    private fun writeExecScript(file: File, content: String) {
        file.writeText(content)
        file.setExecutable(true, false)
        file.setReadable(true, false)
    }

    private fun downloadFile(urlStr: String, dest: File, onPercent: (Int) -> Unit) {
        var currentUrl = urlStr
        var redirects = 0
        var conn: HttpURLConnection
        while (true) {
            conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "OsTerminal/1.0 (Android)")
            }
            val code = conn.responseCode
            if (code in 301..308 && redirects < 6) {
                val loc = conn.getHeaderField("Location")
                    ?: throw IllegalStateException("Redirect thiếu Location")
                conn.disconnect()
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
            } else if (code == 200) {
                break
            } else {
                conn.disconnect()
                throw IllegalStateException("HTTP $code khi tải $currentUrl")
            }
        }

        val total = conn.contentLengthLong
        var readTotal = 0L
        var lastPct = -1
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    readTotal += n
                    if (total > 0) {
                        val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onPercent(pct)
                        }
                    }
                }
            }
        }
        conn.disconnect()
    }

    private fun extractTarGz(archive: File, destDir: File, onFile: (Int) -> Unit) {
        val canonicalRoot = destDir.canonicalPath
        var count = 0
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val cleanName = entry.name.removePrefix("./").removePrefix("/")
                if (cleanName.isNotEmpty() && !cleanName.contains("..")) {
                    val target = File(destDir, cleanName)
                    if (target.canonicalPath.startsWith(canonicalRoot)) {
                        when {
                            entry.isDirectory -> {
                                target.mkdirs()
                            }
                            entry.isSymbolicLink -> {
                                target.parentFile?.mkdirs()
                                if (target.exists()) target.delete()
                                runCatching { Os.symlink(entry.linkName, target.absolutePath) }
                            }
                            entry.isLink -> {
                                target.parentFile?.mkdirs()
                                val linked = File(destDir, entry.linkName.removePrefix("./").removePrefix("/"))
                                if (target.exists()) target.delete()
                                runCatching { Os.link(linked.absolutePath, target.absolutePath) }
                                    .onFailure {
                                        if (linked.exists()) runCatching { linked.copyTo(target, overwrite = true) }
                                    }
                            }
                            entry.isFile -> {
                                target.parentFile?.mkdirs()
                                if (target.exists()) target.delete()
                                FileOutputStream(target).use { fos -> tar.copyTo(fos) }
                                val mode = entry.mode
                                if ((mode and 0b001_001_001) != 0) {
                                    target.setExecutable(true, false)
                                }
                                target.setReadable(true, false)
                            }
                        }
                        count++
                        onFile(count)
                    }
                }
                entry = tar.nextEntry
            }
        }
    }
}
