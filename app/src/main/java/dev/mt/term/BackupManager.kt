package dev.mt.term

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.*
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class BackupManager(context: Context) {
    private val app = context.applicationContext
    private val limit = 512L * 1024 * 1024

    fun export(uri: Uri, progress: (Int) -> Unit): String = try {
        var count = 0
        var links = 0
        val out = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("تعذر فتح الملف")
        GZIPOutputStream(BufferedOutputStream(out)).use { gz ->
            val json = Prefs(app).toJson().toByteArray()
            entry(gz, "prefs.json", json.size.toLong(), '0', 384)
            gz.write(json); pad(gz, json.size.toLong())
            fun walk(dir: File, path: String) {
                for (f in dir.listFiles() ?: throw IOException("تعذرت قراءة $path")) {
                    val name = "$path/${f.name}"
                    when {
                        Files.isSymbolicLink(f.toPath()) -> links++
                        f.isDirectory -> { entry(gz, "$name/", 0, '5', 448); walk(f, name) }
                        f.isFile -> {
                            val size = f.length()
                            entry(gz, name, size, '0', if (f.canExecute()) 448 else 384)
                            f.inputStream().use { copy(it, gz, size) }
                            pad(gz, size)
                            progress(++count)
                        }
                    }
                }
            }
            walk(app.filesDir, "files")
            gz.write(ByteArray(1024))
        }
        "تم تصدير $count ملف" + if (links > 0) " (تُجوهل $links رابط رمزي)" else ""
    } catch (e: Exception) {
        runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
        throw e
    }

    fun restore(uri: Uri, progress: (Int) -> Unit): String {
        val stage = File(app.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            var json: String? = null
            var count = 0
            var total = 0L
            var longName: String? = null
            val src = app.contentResolver.openInputStream(uri) ?: throw IOException("تعذر فتح الملف")
            DataInputStream(GZIPInputStream(BufferedInputStream(src))).use { input ->
                val h = ByteArray(512)
                while (true) {
                    input.readFully(h)
                    if (h.all { it == 0.toByte() }) break
                    if (octal(h, 148, 8) != checksum(h).toLong()) throw IOException("ترويسة تالفة")
                    val size = octal(h, 124, 12)
                    total += size
                    if (size < 0 || total > limit) throw IOException("الأرشيف أكبر من الحد المسموح")
                    val type = h[156].toInt().toChar()
                    if (type == 'L') {
                        if (size > 4096) throw IOException("اسم طويل جداً")
                        val b = ByteArray(size.toInt()); input.readFully(b); skip(input, padding(size))
                        longName = String(b).trimEnd('\u0000')
                        continue
                    }
                    val name = longName ?: text(h, 0, 100)
                    longName = null
                    if (name.startsWith("/") || name.split('/').contains("..")) throw IOException("مسار مرفوض: $name")
                    when {
                        name == "prefs.json" && type == '0' -> {
                            if (size > 65536) throw IOException("ملف إعدادات غير صالح")
                            val b = ByteArray(size.toInt()); input.readFully(b); json = String(b)
                        }
                        name.startsWith("files/") && type == '5' -> inside(stage, name.removePrefix("files/")).mkdirs()
                        name.startsWith("files/") && type == '0' -> {
                            val f = inside(stage, name.removePrefix("files/"))
                            f.parentFile?.mkdirs()
                            f.outputStream().use { copy(input, it, size) }
                            if (octal(h, 100, 8) and 64L != 0L) f.setExecutable(true, true)
                            progress(++count)
                        }
                        else -> throw IOException("عنصر غير مدعوم: $name")
                    }
                    skip(input, padding(size))
                }
                val rest = ByteArray(4096)
                while (input.read(rest) >= 0) Unit
            }
            val prefs = json ?: throw IOException("ليست نسخة تيرموس: ملف الإعدادات مفقود")
            org.json.JSONObject(prefs)
            merge(stage, app.filesDir)
            Prefs(app).fromJson(prefs)
            return "تمت استعادة $count ملف"
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun merge(from: File, root: File) {
        from.walkTopDown().drop(1).forEach { f ->
            val rel = f.relativeTo(from).path
            if (Files.isSymbolicLink(File(root, rel).toPath())) Files.delete(File(root, rel).toPath())
            val dest = inside(root, rel)
            if (f.isDirectory) { if (!dest.isDirectory && !dest.mkdirs()) throw IOException("تعذر إنشاء $rel") }
            else { f.copyTo(dest, overwrite = true); dest.setExecutable(f.canExecute(), true) }
        }
    }
    private fun inside(root: File, rel: String): File {
        val f = File(root, rel).canonicalFile
        if (!f.path.startsWith(root.canonicalPath + File.separator)) throw IOException("مسار خارج المجلد: $rel")
        return f
    }

    private fun entry(out: OutputStream, name: String, size: Long, type: Char, mode: Int) {
        val bytes = name.toByteArray()
        if (bytes.size > 100) {
            val len = bytes.size + 1L
            header(out, "././@LongLink".toByteArray(), len, 'L', 384)
            out.write(bytes); out.write(0); pad(out, len)
        }
        header(out, bytes, size, type, mode)
    }
    private fun header(out: OutputStream, name: ByteArray, size: Long, type: Char, mode: Int) {
        val h = ByteArray(512)
        fun put(s: String, at: Int) { s.toByteArray().copyInto(h, at) }
        fun num(v: Long, at: Int, len: Int) = put(java.lang.Long.toOctalString(v).padStart(len - 1, '0'), at)
        name.copyInto(h, 0, 0, minOf(name.size, 100))
        num(mode.toLong(), 100, 8); num(0, 108, 8); num(0, 116, 8)
        num(size, 124, 12); num(System.currentTimeMillis() / 1000, 136, 12)
        h[156] = type.code.toByte()
        put("ustar", 257); put("00", 263)
        num(checksum(h).toLong(), 148, 7)
        h[155] = ' '.code.toByte()
        out.write(h)
    }
    private fun checksum(h: ByteArray) = h.indices.sumOf { if (it in 148..155) 32 else h[it].toInt() and 255 }
    private fun text(h: ByteArray, at: Int, len: Int) = String(h, at, len).substringBefore('\u0000')
    private fun octal(h: ByteArray, at: Int, len: Int) =
        text(h, at, len).trim().toLongOrNull(8) ?: throw IOException("رقم تالف في الترويسة")
    private fun padding(size: Long) = ((512 - size % 512) % 512).toInt()
    private fun pad(out: OutputStream, size: Long) = out.write(ByteArray(padding(size)))
    private fun skip(input: DataInputStream, n: Int) = input.readFully(ByteArray(n))
    private fun copy(input: InputStream, out: OutputStream, size: Long) {
        val buf = ByteArray(8192)
        var left = size
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw EOFException("انتهى الملف مبكراً")
            out.write(buf, 0, n); left -= n
        }
    }
}
