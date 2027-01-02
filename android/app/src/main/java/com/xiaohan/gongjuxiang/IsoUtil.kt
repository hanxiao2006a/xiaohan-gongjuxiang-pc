package com.xiaohan.gongjuxiang

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** ISO9660+Joliet 镜像制作/解压（不压缩数据，可刻录）。单文件 <4GB。 */
object IsoUtil {
    private const val SEC = 2048
    private fun secs(n: Long) = maxOf(1L, (n + SEC - 1) / SEC)

    private class Node(val name: String, val dir: Boolean, val uri: Uri? = null, val size: Long = 0) {
        val children = LinkedHashMap<String, Node>()
        var parent: Node? = null
        var extent = 0L
        var iso = ""
        var joliet = ""
    }

    fun compressIso(ctx: Context, src: DocumentFile, out: OutputStream, volumeId: String = "XIAOHAN"): Int {
        val root = Node("", true)
        var count = 0
        fun add(f: DocumentFile, node: Node) {
            for (c in f.listFiles()) {
                val name = c.name ?: continue
                if (c.isDirectory) {
                    val d = Node(name, true).apply { parent = node }
                    node.children[name] = d; add(c, d)
                } else {
                    val size = c.length()
                    if (size >= 4294967296L) error("ISO 单文件须小于 4GB：$name")
                    node.children[name] = Node(name, false, c.uri, size).apply { parent = node }
                    count++
                }
            }
        }
        if (src.isDirectory) add(src, root)
        else {
            val name = src.name ?: "file"
            root.children[name] = Node(name, false, src.uri, src.length()).apply { parent = root }
            count = 1
        }
        fun clean(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_").uppercase().ifEmpty { "_" }
        fun assign(node: Node) {
            val used = HashSet<String>()
            for (c in node.children.values) {
                val dot = c.name.lastIndexOf('.')
                var stem = c.name; var ext = ""
                if (dot > 0 && !c.dir) { stem = c.name.substring(0, dot); ext = c.name.substring(dot + 1) }
                val base = clean(stem).take(8); val e = clean(ext).take(3)
                var cand = base + if (e.isNotEmpty()) ".$e" else ""; var i = 1
                while (cand in used) { val suf = "~${i++}"; cand = base.take(8 - suf.length) + suf + if (e.isNotEmpty()) ".$e" else "" }
                used.add(cand); c.iso = cand; c.joliet = c.name.take(64)
                if (c.dir) assign(c)
            }
        }
        assign(root)
        val dirs = ArrayList<Node>().apply { add(root) }
        var di = 0
        while (di < dirs.size) { for (c in dirs[di].children.values) if (c.dir) dirs.add(c); di++ }
        val files = ArrayList<Node>()
        fun collect(n: Node) { for (c in n.children.values) if (c.dir) collect(c) else files.add(c) }
        collect(root)

        fun u16be(s: String) = s.toByteArray(Charsets.UTF_16BE)
        fun record(extent: Long, size: Long, name: ByteArray, isDir: Boolean): ByteArray {
            val len = 33 + name.size + if (name.size % 2 == 0) 1 else 0
            val r = ByteArray(len); val v = ByteBuffer.wrap(r)
            r[0] = len.toByte()
            v.order(ByteOrder.LITTLE_ENDIAN); v.putInt(2, extent.toInt()); v.putInt(10, size.toInt())
            v.order(ByteOrder.BIG_ENDIAN); v.putInt(6, extent.toInt()); v.putInt(14, size.toInt())
            r.set(18, byteArrayOf(126, 1, 1, 0, 0, 0, 0))
            r[25] = if (isDir) 2 else 0
            v.order(ByteOrder.LITTLE_ENDIAN); v.putShort(28, 1)
            v.order(ByteOrder.BIG_ENDIAN); v.putShort(30, 1)
            r[32] = name.size.toByte(); name.copyInto(r, 33)
            return r
        }
        fun dirData(node: Node, joliet: Boolean, extOf: (Node) -> Long, sizeOf: (Node) -> Long): ByteArray {
            val recs = ArrayList<ByteArray>()
            recs.add(record(extOf(node), sizeOf(node), byteArrayOf(0), true))
            val par = node.parent ?: node
            recs.add(record(extOf(par), sizeOf(par), byteArrayOf(1), true))
            for (c in node.children.values) {
                val nb = if (joliet) u16be(c.joliet) else (c.iso + if (c.dir) "" else ";1").toByteArray(Charsets.US_ASCII)
                recs.add(record(if (c.dir) extOf(c) else c.extent, if (c.dir) sizeOf(c) else c.size, nb, c.dir))
            }
            val bos = ByteArrayOutputStream(); var pos = 0
            for (r in recs) {
                if (pos % SEC + r.size > SEC) { val pad = SEC - pos % SEC; bos.write(ByteArray(pad)); pos += pad }
                bos.write(r); pos += r.size
            }
            if (pos % SEC != 0) bos.write(ByteArray(SEC - pos % SEC))
            return bos.toByteArray()
        }
        val dSize = HashMap<Node, Long>(); val jSize = HashMap<Node, Long>(); val jExt = HashMap<Node, Long>()
        dirs.forEach { it.extent = 1; jExt[it] = 1 }
        dirs.forEach {
            dSize[it] = dirData(it, false, { 1 }, { 0 }).size.toLong()
            jSize[it] = dirData(it, true, { 1 }, { 0 }).size.toLong()
        }
        fun pathTable(joliet: Boolean, big: Boolean): ByteArray {
            val bos = ByteArrayOutputStream()
            val idx = dirs.withIndex().associate { it.value to it.index + 1 }
            for (d in dirs) {
                val name = if (d.parent == null) byteArrayOf(0)
                    else if (joliet) u16be(d.joliet) else d.iso.toByteArray(Charsets.US_ASCII)
                val h = ByteArray(8 + name.size + if (name.size % 2 == 1) 1 else 0)
                val v = ByteBuffer.wrap(h).order(if (big) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
                h[0] = name.size.toByte()
                v.putInt(2, (if (joliet) jExt[d]!! else d.extent).toInt())
                v.putShort(6, (d.parent?.let { idx[it] } ?: 1).toShort())
                name.copyInto(h, 8); bos.write(h)
            }
            return bos.toByteArray()
        }
        val ptSize = pathTable(false, false).size.toLong()
        val jptSize = pathTable(true, false).size.toLong()
        var cur = 19L
        val ptL = cur; cur += secs(ptSize); val ptM = cur; cur += secs(ptSize)
        val jptL = cur; cur += secs(jptSize); val jptM = cur; cur += secs(jptSize)
        dirs.forEach { it.extent = cur; cur += secs(dSize[it]!!) }
        dirs.forEach { jExt[it] = cur; cur += secs(jSize[it]!!) }
        files.forEach { it.extent = cur; if (it.size > 0) cur += secs(it.size) }
        val total = cur

        fun descriptor(kind: Int, vol: String, ptSz: Long, pL: Long, pM: Long,
                       rootExt: Long, rootSize: Long, joliet: Boolean): ByteArray {
            val d = ByteArray(SEC); val v = ByteBuffer.wrap(d)
            d[0] = kind.toByte(); "CD001".toByteArray(Charsets.US_ASCII).copyInto(d, 1); d[6] = 1
            (if (joliet) u16be(vol.take(16)) else clean(vol).take(32).toByteArray(Charsets.US_ASCII)).copyInto(d, 40)
            v.order(ByteOrder.LITTLE_ENDIAN); v.putInt(80, total.toInt())
            v.order(ByteOrder.BIG_ENDIAN); v.putInt(84, total.toInt())
            if (joliet) "%/@".toByteArray(Charsets.US_ASCII).copyInto(d, 88)
            v.order(ByteOrder.LITTLE_ENDIAN); v.putShort(120, 1); v.putShort(124, 1); v.putShort(128, SEC.toShort())
            v.order(ByteOrder.BIG_ENDIAN); v.putShort(122, 1); v.putShort(126, 1); v.putShort(130, SEC.toShort())
            v.order(ByteOrder.LITTLE_ENDIAN); v.putInt(132, ptSz.toInt()); v.putInt(140, pL.toInt())
            v.order(ByteOrder.BIG_ENDIAN); v.putInt(136, ptSz.toInt()); v.putInt(148, pM.toInt())
            record(rootExt, rootSize, byteArrayOf(0), true).copyInto(d, 156)
            return d
        }
        fun writePadded(b: ByteArray) {
            out.write(b)
            val pad = (secs(b.size.toLong()) * SEC - b.size).toInt()
            if (pad > 0) out.write(ByteArray(pad))
        }
        out.write(ByteArray(SEC * 16))
        out.write(descriptor(1, volumeId, ptSize, ptL, ptM, root.extent, dSize[root]!!, false))
        out.write(descriptor(2, volumeId, jptSize, jptL, jptM, jExt[root]!!, jSize[root]!!, true))
        val term = ByteArray(SEC); term[0] = 255.toByte()
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(term, 1); term[6] = 1
        out.write(term)
        writePadded(pathTable(false, false)); writePadded(pathTable(false, true))
        writePadded(pathTable(true, false)); writePadded(pathTable(true, true))
        dirs.forEach { out.write(dirData(it, false, { n -> n.extent }, { n -> dSize[n]!! })) }
        dirs.forEach { out.write(dirData(it, true, { n -> jExt[n]!! }, { n -> jSize[n]!! })) }
        for (f in files) {
            if (f.size == 0L) continue
            var written = 0L
            ctx.contentResolver.openInputStream(f.uri!!)?.use { input ->
                val buf = ByteArray(262144)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); written += n
                }
            } ?: error("读不了文件：${f.name}")
            val pad = (secs(f.size) * SEC - written).toInt()
            if (pad > 0) out.write(ByteArray(pad))
        }
        out.flush()
        return count
    }

    fun decompressIso(ctx: Context, input: java.io.InputStream, destDir: DocumentFile): Int {
        val data = input.readBytes()
        if (data.size < 19 * SEC) error("不是有效的 ISO 镜像（文件太小）")
        var rootExtent = -1L; var rootSize = 0L; var joliet = false
        for (sec in 16 until 32) {
            val off = sec * SEC
            if (String(data, off + 1, 5, Charsets.US_ASCII) != "CD001") break
            val kind = data[off].toInt() and 0xFF
            if (kind == 255) break
            val v = ByteBuffer.wrap(data, off + 156, 34).order(ByteOrder.LITTLE_ENDIAN)
            if (kind == 2 && data[off + 88] == '%'.code.toByte() && data[off + 89] == '/'.code.toByte()) {
                rootExtent = v.getInt(2).toLong() and 0xFFFFFFFFL
                rootSize = v.getInt(10).toLong() and 0xFFFFFFFFL
                joliet = true; break
            }
            if (kind == 1) {
                rootExtent = v.getInt(2).toLong() and 0xFFFFFFFFL
                rootSize = v.getInt(10).toLong() and 0xFFFFFFFFL
            }
        }
        if (rootExtent < 0) error("不是有效的 ISO 镜像（找不到 ISO9660 卷描述符）")
        var count = 0
        fun ensureDir(parent: DocumentFile, name: String): DocumentFile =
            parent.findFile(name)?.takeIf { it.isDirectory } ?: parent.createDirectory(name)
                ?: error("建不了文件夹：$name")
        fun walk(extent: Long, size: Long, dest: DocumentFile) {
            var off = (extent * SEC).toInt(); val end = off + size.toInt()
            while (off < end) {
                val len = data[off].toInt() and 0xFF
                if (len == 0) { off = (off / SEC + 1) * SEC; continue }
                val v = ByteBuffer.wrap(data, off, len).order(ByteOrder.LITTLE_ENDIAN)
                val eExtent = v.getInt(2).toLong() and 0xFFFFFFFFL
                val eSize = v.getInt(10).toLong() and 0xFFFFFFFFL
                val isDir = (data[off + 25].toInt() and 2) != 0
                val nl = data[off + 32].toInt() and 0xFF
                val raw = data.copyOfRange(off + 33, off + 33 + nl)
                off += len
                if (nl == 1 && (raw[0].toInt() == 0 || raw[0].toInt() == 1)) continue
                val name = if (joliet) String(raw, Charsets.UTF_16BE)
                    else String(raw, Charsets.US_ASCII).substringBefore(';')
                if (name.contains('/') || name.contains('\\') || name == "..") continue
                if (isDir) walk(eExtent, eSize, ensureDir(dest, name))
                else {
                    val start = (eExtent * SEC).toInt()
                    if (start + eSize > data.size) error("ISO 损坏：$name 超出镜像大小")
                    dest.findFile(name)?.delete()
                    val file = dest.createFile("application/octet-stream", name) ?: error("建不了文件：$name")
                    ctx.contentResolver.openOutputStream(file.uri)?.use {
                        it.write(data, start, eSize.toInt())
                    }
                    count++
                }
            }
        }
        walk(rootExtent, rootSize, destDir)
        return count
    }
}

private fun ByteArray.set(offset: Int, bytes: ByteArray) { bytes.copyInto(this, offset) }
