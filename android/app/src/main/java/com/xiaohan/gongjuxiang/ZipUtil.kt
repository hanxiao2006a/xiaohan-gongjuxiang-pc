package com.xiaohan.gongjuxiang

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 手机端压缩/解压缩（ZIP，标准库）。解压做路径穿越防护。 */
object ZipUtil {
    fun compress(ctx: Context, src: DocumentFile, out: OutputStream): Int {
        var count = 0
        ZipOutputStream(out).use { zip ->
            fun add(f: DocumentFile, prefix: String) {
                val name = prefix + (f.name ?: "file")
                if (f.isDirectory) {
                    zip.putNextEntry(ZipEntry("$name/")); zip.closeEntry()
                    f.listFiles().forEach { add(it, "$name/") }
                } else {
                    zip.putNextEntry(ZipEntry(name))
                    ctx.contentResolver.openInputStream(f.uri)?.use { it.copyTo(zip) }
                    zip.closeEntry(); count++
                }
            }
            add(src, "")
        }
        return count
    }

    fun decompress(ctx: Context, input: InputStream, destDir: DocumentFile): Int {
        var count = 0
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val parts = entry.name.replace('\\', '/').split('/')
                    .filter { it.isNotEmpty() && it != "." }
                require(parts.none { it == ".." }) { "压缩包含非法路径，已拒绝" }
                var dir = destDir
                for (part in parts.dropLast(1)) {
                    dir = dir.findFile(part)?.takeIf { it.isDirectory }
                        ?: dir.createDirectory(part)
                        ?: error("无法创建文件夹 $part")
                }
                if (!entry.isDirectory && parts.isNotEmpty()) {
                    val name = parts.last()
                    dir.findFile(name)?.delete()
                    val file = dir.createFile("application/octet-stream", name)
                        ?: error("无法创建文件 $name")
                    ctx.contentResolver.openOutputStream(file.uri)?.use { zip.copyTo(it) }
                    count++
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return count
    }
}
