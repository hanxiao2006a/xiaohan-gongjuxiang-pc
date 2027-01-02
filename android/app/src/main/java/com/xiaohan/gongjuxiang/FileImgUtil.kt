package com.xiaohan.gongjuxiang

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 文件转图片 v1.6.9（与 HTML/PC 版互通）：文件 AES-256-GCM 加密后
 * 内嵌进 PNG 自定义块 xhFd；图片转文件提取解密还原。
 * ⚠️ 图片不能压缩/改尺寸/转格式/截图保存，否则内嵌数据损坏无法转回。
 * ⚠️ 忘记密码无法恢复，没有后门找回。
 */
object FileImgUtil {
    private val MAGIC = "XHIMG1\n".toByteArray(Charsets.UTF_8)
    private val CHUNK = "xhFd".toByteArray(Charsets.US_ASCII)
    private val PNG_SIG = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private fun key(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 100_000, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    private fun chunk(type: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun u32(v: Long) {
            out.write((v shr 24).toInt()); out.write((v shr 16).toInt())
            out.write((v shr 8).toInt()); out.write(v.toInt())
        }
        u32(data.size.toLong()); out.write(type); out.write(data)
        val crc = CRC32(); crc.update(type); crc.update(data); u32(crc.value)
        return out.toByteArray()
    }

    private fun basePng(): ByteArray {
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(21, 94, 138))
        val p = Paint().apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; isAntiAlias = true
        }
        p.textSize = 44f; c.drawText("晓寒工具箱", 256f, 240f, p)
        p.textSize = 30f; c.drawText("加密文件图片", 256f, 310f, p)
        p.color = Color.rgb(252, 211, 77); p.textSize = 24f
        c.drawText("请勿压缩 / 改尺寸 / 转格式", 256f, 400f, p)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    fun fileToImage(name: String, data: ByteArray, password: String): ByteArray {
        require(password.isNotEmpty()) { "必须设密码。⚠️ 忘记密码无法恢复，请记牢。" }
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt),
            GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(data)
        val nb = name.toByteArray(Charsets.UTF_8)
        val payload = ByteArrayOutputStream().apply {
            write(MAGIC); write(0); write(0)               // 无密码提示
            write(nb.size shr 8); write(nb.size and 255); write(nb)
            write(salt); write(iv); write(ct)
        }.toByteArray()
        val png = basePng()
        return png.copyOfRange(0, png.size - 12) + chunk(CHUNK, payload) +
            png.copyOfRange(png.size - 12, png.size)
    }

    private fun extract(png: ByteArray): ByteArray {
        require(png.size > 8 && png.copyOfRange(0, 8).contentEquals(PNG_SIG)) {
            "不是 PNG 图片。文件转图片生成的必须是原样 PNG，转成 JPG/WebP 后数据就没了。"
        }
        var pos = 8
        fun u32(o: Int): Long =
            ((png[o].toLong() and 255) shl 24) or ((png[o + 1].toLong() and 255) shl 16) or
                ((png[o + 2].toLong() and 255) shl 8) or (png[o + 3].toLong() and 255)
        while (pos + 8 <= png.size) {
            val len = u32(pos).toInt()
            val type = png.copyOfRange(pos + 4, pos + 8)
            if (pos + 8 + len > png.size) break
            if (type.contentEquals(CHUNK)) {
                val data = png.copyOfRange(pos + 8, pos + 8 + len)
                val crc = CRC32(); crc.update(type); crc.update(data)
                require(crc.value == u32(pos + 8 + len)) {
                    "图片内嵌数据校验失败，图片可能被压缩/改尺寸/重新保存过，已损坏无法转回。"
                }
                return data
            }
            if (String(type, Charsets.US_ASCII) == "IEND") break
            pos += 12 + len
        }
        error("这张图片里没有内嵌的加密文件。可能被压缩、改尺寸、转格式或截图保存过，" +
            "那样数据会被去掉，无法转回。请用当初生成的那张原图 PNG。")
    }

    /** 返回 (原文件名, 文件字节)。 */
    fun imageToFile(png: ByteArray, password: String): Pair<String, ByteArray> {
        require(password.isNotEmpty()) { "先填解密密码。" }
        val payload = extract(png)
        require(payload.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            "内嵌数据格式不对（或图片已损坏）。"
        }
        var off = MAGIC.size
        val hl = ((payload[off].toInt() and 255) shl 8) or (payload[off + 1].toInt() and 255)
        off += 2 + hl
        val nl = ((payload[off].toInt() and 255) shl 8) or (payload[off + 1].toInt() and 255)
        off += 2
        val name = String(payload, off, nl, Charsets.UTF_8); off += nl
        val salt = payload.copyOfRange(off, off + 16)
        val iv = payload.copyOfRange(off + 16, off + 28)
        val ct = payload.copyOfRange(off + 28, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(password, salt),
            GCMParameterSpec(128, iv))
        val plain = try {
            cipher.doFinal(ct)
        } catch (e: Exception) {
            error("密码不正确或图片数据已损坏，解密失败。⚠️ 忘记密码无法恢复，没有后门找回。")
        }
        return name.substringAfterLast('/').substringAfterLast('\\') to plain
    }
}
