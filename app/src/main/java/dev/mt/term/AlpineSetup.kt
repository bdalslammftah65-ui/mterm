package dev.mt.term

import android.content.Context
import android.system.Os
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

object AlpineSetup {
    private const val ASSET = "alpine-minirootfs.tar.gz"
    @Volatile var lastError: String = ""

    private fun rootDir(c: Context) = File(c.filesDir, "alpine")
    private fun readyFlag(c: Context) = File(rootDir(c), ".ready")
    private fun prootBin(c: Context) = File(c.applicationInfo.nativeLibraryDir, "libproot.so")
    private fun loaderBin(c: Context) = File(c.applicationInfo.nativeLibraryDir, "libproot_loader.so")
    fun launcher(c: Context) = File(c.filesDir, "alpine-sh")

    fun isBundled(c: Context): Boolean {
        val proot = prootBin(c)
        if (!proot.exists()) {
            lastError = "missing proot: ${proot.path}"
            return false
        }
        val hasAsset = runCatching { c.assets.open(ASSET).use { true } }.getOrElse {
            lastError = "missing asset: ${it.message}"
            false
        }
        return hasAsset
    }

    fun isReady(c: Context): Boolean = readyFlag(c).exists() && launcher(c).canExecute()

    fun installIfNeeded(c: Context): Boolean {
        if (isReady(c)) return true
        if (!isBundled(c)) return false
        return try {
            val root = rootDir(c)
            if (root.exists()) root.deleteRecursively()
            root.mkdirs()

            c.assets.open(ASSET).use { raw ->
                GZIPInputStream(BufferedInputStream(raw, 65536)).use { gz ->
                    extractTar(gz, root)
                }
            }

            File(root, "etc/resolv.conf").apply {
                parentFile?.mkdirs()
                writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
            }

            File(root, "root/.profile").apply {
                parentFile?.mkdirs()
                writeText(
                    """
                    export HOME=/root
                    export TERM=xterm-256color
                    export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
                    PS1='$([ "${'$'}PWD" = "${'$'}HOME" ] && echo "~" || echo "${'$'}{PWD##*/}") $ '
                    """.trimIndent() + "\n"
                )
            }

            File(root, "usr/local/bin/pkg").apply {
                parentFile?.mkdirs()
                writeText(
                    """
                    #!/bin/sh
                    cmd="${'$'}1"
                    [ -n "${'$'}cmd" ] && shift
                    case "${'$'}cmd" in
                      install|add) exec apk add --no-cache "${'$'}@" ;;
                      remove|del|uninstall) exec apk del "${'$'}@" ;;
                      update) exec apk update "${'$'}@" ;;
                      upgrade) exec apk update && exec apk upgrade "${'$'}@" ;;
                      search) exec apk search "${'$'}@" ;;
                      info|show) exec apk info "${'$'}@" ;;
                      list) exec apk list --installed "${'$'}@" ;;
                      *) echo "Usage: pkg {install|remove|update|upgrade|search|info|list} [packages...]" ;;
                    esac
                    """.trimIndent() + "\n"
                )
                Os.chmod(path, 0x1ED)
            }

            val proot = prootBin(c).path
            val loader = loaderBin(c)
            val loaderLine = if (loader.exists()) "export PROOT_LOADER=\"${loader.path}\"" else ""
            launcher(c).apply {
                writeText(
                    """
                    #!/system/bin/sh
                    export PROOT_TMP_DIR="${c.cacheDir.path}"
                    $loaderLine
                    unset LD_PRELOAD
                    exec "$proot" \
                      -0 \
                      -r "${root.path}" \
                      -b /dev \
                      -b /proc \
                      -b /sys \
                      -b /sdcard \
                      -w /root \
                      /usr/bin/env -i \
                      HOME=/root \
                      TERM=xterm-256color \
                      COLORTERM=truecolor \
                      LANG=en_US.UTF-8 \
                      PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
                      /bin/sh -l
                    """.trimIndent() + "\n"
                )
                Os.chmod(path, 0x1ED)
            }

            readyFlag(c).writeText("ok")
            lastError = ""
            true
        } catch (t: Throwable) {
            lastError = "setup err: ${t.javaClass.simpleName}: ${t.message}"
            false
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipFully(input: InputStream, count: Long) {
        var rem = count
        val buf = ByteArray(8192)
        while (rem > 0) {
            val n = input.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
            if (n <= 0) break
            rem -= n
        }
    }

    private fun readString(h: ByteArray, off: Int, len: Int): String {
        var end = off
        val max = off + len
        while (end < max && h[end] != 0.toByte()) end++
        return String(h, off, end - off, Charsets.UTF_8)
    }

    private fun readOctal(h: ByteArray, off: Int, len: Int): Long {
        val s = readString(h, off, len).trim()
        if (s.isEmpty()) return 0L
        return s.toLongOrNull(8) ?: 0L
    }

    private fun extractTar(input: InputStream, root: File) {
        val header = ByteArray(512)
        val rootCanonical = root.canonicalPath + File.separator
        var longName: String? = null
        var longLink: String? = null
        val hardlinks = mutableListOf<Pair<File, String>>()
        val buf = ByteArray(16384)

        while (true) {
            if (readFully(input, header) < 512) break
            if (header.all { it == 0.toByte() }) break

            val size = readOctal(header, 124, 12)
            val pad = (512 - (size % 512)) % 512
            val mode = readOctal(header, 100, 8).toInt()
            val type = header[156].toInt().toChar()

            if (type == 'L' || type == 'K') {
                val data = ByteArray(size.toInt())
                readFully(input, data)
                skipFully(input, pad)
                val text = String(data, Charsets.UTF_8).trimEnd('\u0000')
                if (type == 'L') longName = text else longLink = text
                continue
            }

            if (type == 'x' || type == 'g') {
                skipFully(input, size + pad)
                continue
            }

            val prefix = readString(header, 345, 155)
            val rawName = longName ?: run {
                val n = readString(header, 0, 100)
                if (prefix.isNotEmpty()) "$prefix/$n" else n
            }
            val linkTarget = longLink ?: readString(header, 157, 100)
            longName = null
            longLink = null

            val clean = rawName.removePrefix("./").trimStart('/')
            if (clean.isEmpty()) {
                skipFully(input, size + pad)
                continue
            }

            val out = File(root, clean)
            if (!out.canonicalPath.startsWith(rootCanonical) && out.canonicalPath != root.canonicalPath) {
                skipFully(input, size + pad)
                continue
            }

            when (type) {
                '5' -> {
                    out.mkdirs()
                    skipFully(input, size + pad)
                    runCatching { if (mode != 0) Os.chmod(out.path, mode and 0xFFF) }
                }
                '2' -> {
                    out.parentFile?.mkdirs()
                    if (out.exists()) out.delete()
                    runCatching { Os.symlink(linkTarget, out.path) }
                    skipFully(input, size + pad)
                }
                '1' -> {
                    hardlinks.add(out to linkTarget.removePrefix("./").trimStart('/'))
                    skipFully(input, size + pad)
                }
                '0', '\u0000' -> {
                    out.parentFile?.mkdirs()
                    if (out.exists()) out.delete()
                    FileOutputStream(out).use { fos ->
                        var rem = size
                        while (rem > 0) {
                            val n = input.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            rem -= n
                        }
                    }
                    skipFully(input, pad)
                    runCatching { if (mode != 0) Os.chmod(out.path, mode and 0xFFF) }
                }
                else -> skipFully(input, size + pad)
            }
        }

        hardlinks.forEach { (dst, targetRel) ->
            val src = File(root, targetRel)
            dst.parentFile?.mkdirs()
            if (dst.exists()) dst.delete()
            if (src.exists()) runCatching { Os.link(src.path, dst.path) }
        }
    }
}
