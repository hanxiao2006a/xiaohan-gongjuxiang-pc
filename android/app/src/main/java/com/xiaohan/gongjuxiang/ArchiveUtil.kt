package com.xiaohan.gongjuxiang

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream

/** 手机端 TAR 系列压缩/解压缩：tar / tar.gz / tar.bz2 / tar.xz（commons-compress）。
 *  解压做路径穿越防护。format 取 "tar"|"tar.gz"|"tar.bz2"|"tar.xz"。 */
object ArchiveUtil {

    fun formatOf(name: String): String? {
        val n = name.lowercase()
        return when {
            n.endsWith(".tar.gz") || n.endsWith(".tgz") -> "tar.gz"
            n.endsWith(".tar.bz2") || n.endsWith(".tbz2") -> "tar.bz2"
            n.endsWith(".tar.xz") || n.endsWith(".txz") -> "tar.xz"
            n.endsWith(".tar") -> "tar"
            n.endsWith(".rar") -> "rar"
            n.endsWith(".iso") -> "iso"
            n.endsWith(".zip") -> "zip"
            else -> null
        }
    }

    private fun wrapOut(out: OutputStream, format: String): OutputStream {
        val buf = BufferedOutputStream(out)
        return when (format) {
            "tar.gz" -> GzipCompressorOutputStream(buf)
            "tar.bz2" -> BZip2CompressorOutputStream(buf)
            "tar.xz" -> XZCompressorOutputStream(buf)
            else -> buf
        }
    }

    private fun wrapIn(input: InputStream, format: String): InputStream {
        val buf = BufferedInputStream(input)
        return when (format) {
            "tar.gz" -> GzipCompressorInputStream(buf)
            "tar.bz2" -> BZip2CompressorInputStream(buf)
            "tar.xz" -> XZCompressorInputStream(buf)
            else -> buf
        }
    }

    fun compressTar(ctx: Context, src: DocumentFile, out: OutputStream, format: String): Int {
        var count = 0
        TarArchiveOutputStream(wrapOut(out, format)).use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            fun add(f: DocumentFile, prefix: String) {
                val name = prefix + (f.name ?: "file")
                if (f.isDirectory) {
                    tar.putArchiveEntry(TarArchiveEntry("$name/"))
                    tar.closeArchiveEntry()
                    f.listFiles().forEach { add(it, "$name/") }
                } else {
                    val entry = TarArchiveEntry(name)
                    entry.size = f.length()
                    tar.putArchiveEntry(entry)
                    ctx.contentResolver.openInputStream(f.uri)?.use { it.copyTo(tar) }
                    tar.closeArchiveEntry(); count++
                }
            }
            add(src, "")
            tar.finish()
        }
        return count
    }

    fun decompressTar(ctx: Context, input: InputStream, destDir: DocumentFile, format: String): Int {
        var count = 0
        TarArchiveInputStream(wrapIn(input, format)).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val parts = entry.name.replace('\\', '/').split('/')
                    .filter { it.isNotEmpty() && it != "." }
                require(parts.none { it == ".." }) { "压缩包含非法路径，已拒绝" }
                if (parts.isNotEmpty()) {
                    var dir = destDir
                    val dirParts = if (entry.isDirectory) parts else parts.dropLast(1)
                    for (part in dirParts) {
                        dir = dir.findFile(part)?.takeIf { it.isDirectory }
                            ?: dir.createDirectory(part)
                            ?: error("无法创建文件夹 $part")
                    }
                    if (!entry.isDirectory) {
                        val name = parts.last()
                        dir.findFile(name)?.delete()
                        val file = dir.createFile("application/octet-stream", name)
                            ?: error("无法创建文件 $name")
                        ctx.contentResolver.openOutputStream(file.uri)?.use { tar.copyTo(it) }
                        count++
                    }
                }
                entry = tar.nextEntry
            }
        }
        return count
    }

    /** RAR 解压（junrar，支持 RAR4；RAR5/加密 RAR 请用 PC 版，明说不假装）。
     *  先落临时文件再逐条解到授权文件夹，路径穿越防护。 */
    fun decompressRar(ctx: Context, input: InputStream, destDir: DocumentFile): Int {
        val tmp = java.io.File.createTempFile("xh_rar", ".rar", ctx.cacheDir)
        try {
            tmp.outputStream().use { input.copyTo(it) }
            var count = 0
            com.github.junrar.Archive(tmp).use { archive ->
                for (header in archive.fileHeaders) {
                    if (header.isEncrypted) error("这是加密 RAR，安卓版暂不能解，请用 PC 版输密码解压")
                    val parts = header.fileName.replace('\\', '/').split('/')
                        .filter { it.isNotEmpty() && it != "." }
                    require(parts.none { it == ".." }) { "压缩包含非法路径，已拒绝" }
                    if (parts.isEmpty()) continue
                    var dir = destDir
                    val dirParts = if (header.isDirectory) parts else parts.dropLast(1)
                    for (part in dirParts) {
                        dir = dir.findFile(part)?.takeIf { it.isDirectory }
                            ?: dir.createDirectory(part) ?: error("无法创建文件夹 $part")
                    }
                    if (!header.isDirectory) {
                        val name = parts.last()
                        dir.findFile(name)?.delete()
                        val file = dir.createFile("application/octet-stream", name)
                            ?: error("无法创建文件 $name")
                        ctx.contentResolver.openOutputStream(file.uri)?.use { out ->
                            archive.extractFile(header, out)
                        }
                        count++
                    }
                }
            }
            return count
        } catch (e: com.github.junrar.exception.RarException) {
            error("RAR 解压失败（可能是 RAR5/加密/分卷缺失，请用 PC 版从第一卷解压）：${e.message}")
        } finally { tmp.delete() }
    }
}
