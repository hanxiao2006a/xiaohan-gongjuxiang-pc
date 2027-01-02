package com.xiaohan.gongjuxiang

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.view.MotionEvent
import android.graphics.BitmapFactory
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.documentfile.provider.DocumentFile
import com.google.zxing.integration.android.IntentIntegrator
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * 晓寒工具箱安卓受控端 v1.6.9：只做两样——同步受控 + 压缩/解压缩。
 * 同步受控：扫码/填 PC 地址+配对码，点同意连接后 PC 可管理你授权文件夹内文件、
 * 查看屏幕（你同意录屏后）、同步点按滑动（你开启无障碍后）。随时断开。
 */
class MainActivity : Activity() {
    private lateinit var urlInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var imgPwdInput: EditText
    private lateinit var status: TextView
    @Volatile private var server = ""
    @Volatile private var token = ""
    @Volatile private var polling = false
    private var root: DocumentFile? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    @Volatile private var screenOn = false
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("phone", MODE_PRIVATE)
        prefs.getString("rootUri", null)?.let {
            root = DocumentFile.fromTreeUri(this, Uri.parse(it))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(36, 36, 36, 36)
        }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 16f }
        fun input(hint: String, value: String = "") = EditText(this).apply {
            this.hint = hint; setText(value)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        fun btn(t: String, fn: () -> Unit) = Button(this).apply {
            text = t; setOnClickListener { fn() }
        }
        col.addView(label("🧰 晓寒工具箱受控端 v1.6.9\n同步受控 + 压缩/解压缩"))
        urlInput = input("PC 地址，如 http://192.168.1.10:8867",
            prefs.getString("server", "") ?: "")
        codeInput = input("6 位配对码")
        col.addView(urlInput); col.addView(codeInput)
        col.addView(btn("扫二维码连接") {
            IntentIntegrator(this).setPrompt("扫描 PC 上的配对二维码")
                .setBeepEnabled(false).initiateScan()
        })
        col.addView(btn("同意连接 PC") { connect() })
        col.addView(btn("断开连接") { disconnect() })
        col.addView(btn("📤 文件上传/选择授权文件夹（PC 只能管理这里面的文件）") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE)
        })
        col.addView(btn("开启屏幕查看（系统会弹同意框）") { askScreen() })
        col.addView(btn("开启同步操作（去系统设置开无障碍）") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(btn("🖥 远程控制电脑（需 PC 勾选允许）") { pcControlScreen() })
        col.addView(label("压缩 / 解压缩（手机本机）"))
        col.addView(btn("压缩授权文件夹为 ZIP") { compressRoot("zip") })
        col.addView(btn("压缩授权文件夹为 TAR") { compressRoot("tar") })
        col.addView(btn("压缩授权文件夹为 TAR.GZ") { compressRoot("tar.gz") })
        col.addView(btn("压缩授权文件夹为 TAR.BZ2") { compressRoot("tar.bz2") })
        col.addView(btn("压缩授权文件夹为 TAR.XZ") { compressRoot("tar.xz") })
        col.addView(btn("打包授权文件夹为 ISO 镜像") { compressRoot("iso") })
        col.addView(btn("压缩为 RAR（说明）") {
            say("不能压缩为 RAR：RAR 压缩受 WinRAR 版权限制，手机版不能生成真 RAR。替代：用 ZIP/TAR.GZ；PC 版在本机装有 WinRAR 时可调用它生成 RAR。")
        })
        col.addView(btn("📤 文件上传/选择压缩包/ISO解压到授权文件夹（ZIP/TAR系列/RAR/ISO）") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, REQ_ZIP)
        })
        col.addView(label("🖼 文件转图片 / 图片转文件（加密区）\n" +
            "⚠️ 图片不能压缩、不能改尺寸、不能转 JPG/WebP、不能截图保存，发微信/QQ 要选「原图」，否则数据损坏无法转回。忘记密码无法恢复。"))
        imgPwdInput = input("加密/解密密码（文件转图片用）")
        imgPwdInput.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        col.addView(imgPwdInput)
        col.addView(btn("🖼 文件转图片（加密，存到授权文件夹）") {
            if (imgPwdInput.text.isEmpty()) { say("先填加密密码。⚠️ 忘记密码无法恢复"); return@btn }
            if (root == null) { say("先选择授权文件夹，图片存到那里"); return@btn }
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, REQ_IMG_ENC)
        })
        col.addView(btn("🖼 图片转文件（解密，存到授权文件夹）") {
            if (imgPwdInput.text.isEmpty()) { say("先填解密密码"); return@btn }
            if (root == null) { say("先选择授权文件夹，还原文件存到那里"); return@btn }
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "image/png"
            }, REQ_IMG_DEC)
        })
        status = label("未连接。手机与 PC 连同一 WiFi，PC 打开晓寒工具箱→手机同步管理。")
        col.addView(status)
        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun say(t: String) = ui.post { status.text = t }

    // ---------------- 连接 / 轮询 ----------------
    private fun connect() {
        server = urlInput.text.toString().trim().trimEnd('/')
        val code = codeInput.text.toString().trim()
        if (server.isEmpty() || code.isEmpty()) { say("先填 PC 地址和配对码，或扫二维码"); return }
        thread {
            try {
                val body = JSONObject().put("code", code)
                    .put("name", Build.MODEL).put("platform", "Android").toString()
                val r = http("POST", "/api/phone/register", body.toByteArray(),
                    "application/json")
                val j = JSONObject(r)
                if (!j.optBoolean("ok")) { say("连接失败：" + j.optString("error")); return@thread }
                token = j.getString("token"); polling = true
                getSharedPreferences("phone", MODE_PRIVATE).edit()
                    .putString("server", server).apply()
                say("✅ 已连接 PC。PC 可管理授权文件夹、查看屏幕（需另开）。点断开随时结束。")
                pollLoop()
            } catch (e: Exception) { say("连接失败：" + e.message) }
        }
    }

    private fun disconnect() {
        polling = false; token = ""; stopScreen(); say("已断开连接。")
    }

    private fun pollLoop() {
        while (polling && token.isNotEmpty()) {
            try {
                val j = JSONObject(http("GET", "/api/phone/poll", null, null))
                val cmds = j.optJSONArray("commands") ?: JSONArray()
                for (i in 0 until cmds.length()) execute(cmds.getJSONObject(i))
            } catch (e: Exception) {
                if (polling) say("与 PC 连接中断：" + e.message)
                polling = false
            }
            Thread.sleep(1200)
        }
    }

    private fun execute(c: JSONObject) {
        val id = c.getString("id"); val cmd = c.getString("cmd")
        val args = c.optJSONObject("args") ?: JSONObject()
        thread {
            try {
                val data: Any = when (cmd) {
                    "info" -> JSONObject().put("model", Build.MODEL)
                        .put("android", Build.VERSION.RELEASE)
                        .put("root", root?.name ?: "未授权文件夹")
                    "list" -> listDir(args.optString("path", "/"))
                    "pull" -> pull(id, args.getString("path"))
                    "push" -> push(id, args.getString("name"), args.optString("path", "/"))
                    "delete" -> JSONObject().put("deleted",
                        resolve(args.getString("path"))?.delete() ?: false)
                    "rename" -> JSONObject().put("renamed",
                        resolve(args.getString("path"))?.renameTo(args.getString("new_name"))
                            ?: false)
                    "mkdir" -> mkdir(args.optString("path", "/"),
                        args.optString("name", "新建文件夹"))
                    "compress" -> compressRemote(args.optString("path", "/"), args.optString("format", "zip"))
                    "decompress" -> decompressRemote(args.getString("path"))
                    "screen_start" -> { ui.post { askScreen() }
                        JSONObject().put("message", "已请用户在手机上同意录屏") }
                    "screen_stop" -> { stopScreen(); JSONObject().put("stopped", true) }
                    "tap" -> tap(args.getDouble("x"), args.getDouble("y"))
                    "swipe" -> swipe(args)
                    "key" -> JSONObject().put("done",
                        SyncAccessibilityService.instance?.key(args.getString("name"))
                            ?: error("未开启无障碍同步操作"))
                    else -> error("未知命令 $cmd")
                }
                result(id, true, data)
            } catch (e: Exception) {
                result(id, false, JSONObject().put("error", e.message ?: "失败"))
            }
        }
    }

    private fun result(id: String, ok: Boolean, data: Any) {
        val body = JSONObject().put("id", id).put("ok", ok).put("data", data).toString()
        http("POST", "/api/phone/result", body.toByteArray(), "application/json")
    }

    private fun http(method: String, path: String, body: ByteArray?, ctype: String?): String {
        val conn = URL(server + path).openConnection() as HttpURLConnection
        conn.requestMethod = method; conn.connectTimeout = 8000; conn.readTimeout = 30000
        if (token.isNotEmpty()) conn.setRequestProperty("X-Device-Token", token)
        if (body != null) {
            conn.doOutput = true
            ctype?.let { conn.setRequestProperty("Content-Type", it) }
            conn.outputStream.use { it.write(body) }
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader()?.readText() ?: ""
    }

    // ---------------- 授权文件 ----------------
    private fun requireRoot(): DocumentFile =
        root ?: error("手机尚未选择授权文件夹，请在受控端点「选择授权文件夹」")

    private fun resolve(path: String): DocumentFile? {
        var cur = requireRoot()
        for (part in path.replace('\\', '/').split('/')) {
            if (part.isEmpty() || part == ".") continue
            require(part != "..") { "路径不合法" }
            cur = cur.findFile(part) ?: return null
        }
        return cur
    }

    private fun listDir(path: String): JSONArray {
        val dir = resolve(path) ?: error("路径不存在：$path")
        val arr = JSONArray()
        val base = if (path == "/") "" else path.trimEnd('/')
        (if (dir.isDirectory) dir.listFiles().toList() else listOf(dir))
            .sortedBy { it.name }.forEach { f ->
                arr.put(JSONObject().put("name", f.name)
                    .put("path", "$base/${f.name}")
                    .put("is_dir", f.isDirectory)
                    .put("size", if (f.isDirectory) 0 else f.length()))
            }
        return arr
    }

    private fun reportProgress(id: String, done: Long, total: Long) {
        try {
            val body = JSONObject().put("id", id).put("done", done)
                .put("total", total).toString()
            http("POST", "/api/phone/progress", body.toByteArray(), "application/json")
        } catch (_: Exception) { }
    }

    /** 手机→PC：1MB 分块上传，断线重试并按服务器已收大小断点续传，带进度。 */
    private fun pull(id: String, path: String): JSONObject {
        val f = resolve(path) ?: error("文件不存在：$path")
        require(!f.isDirectory) { "是文件夹，先在手机端压缩再传" }
        val bytes = contentResolver.openInputStream(f.uri)?.readBytes()
            ?: error("无法读取文件")
        val q = URLEncoder.encode(path.trimStart('/'), "UTF-8")
        var offset = 0
        var retries = 0
        while (offset < bytes.size) {
            try {
                val end = minOf(offset + 1024 * 1024, bytes.size)
                val chunk = bytes.copyOfRange(offset, end)
                val r = JSONObject(http("POST",
                    "/api/phone/upload-chunk?path=$q&offset=$offset",
                    chunk, "application/octet-stream"))
                offset = if (r.optBoolean("ok")) end else r.optInt("have", offset)
                reportProgress(id, offset.toLong(), bytes.size.toLong())
                retries = 0
            } catch (e: Exception) {
                if (++retries > 10) throw e
                Thread.sleep(1500)  // 断线等待后从 offset 续传
            }
        }
        val fin = JSONObject(http("POST",
            "/api/phone/upload-finish?path=$q&total=${bytes.size}",
            ByteArray(0), "application/octet-stream"))
        require(fin.optBoolean("ok")) { "服务器校验未通过，已收 " + fin.optInt("have") }
        return JSONObject().put("saved_on_pc", fin.optString("saved"))
            .put("size", bytes.size).put("resumable", true)
    }

    /** PC→手机：Range 分块下载，断线从已下位置续传，带进度。 */
    private fun push(id: String, name: String, dirPath: String): JSONObject {
        val dir = resolve(dirPath) ?: error("目标文件夹不存在")
        val tmpName = "$name.part"
        var have = dir.findFile(tmpName)?.length() ?: 0L
        var total = -1L
        var retries = 0
        while (total < 0 || have < total) {
            try {
                val conn = URL("$server/api/phone/push-file?name=" +
                    URLEncoder.encode(name, "UTF-8")).openConnection()
                    as HttpURLConnection
                conn.setRequestProperty("X-Device-Token", token)
                if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
                val range = conn.getHeaderField("Content-Range") ?: ""
                total = range.substringAfterLast('/').toLongOrNull()
                    ?: conn.contentLengthLong
                val part = dir.findFile(tmpName)
                    ?: dir.createFile("application/octet-stream", tmpName)
                    ?: error("无法创建临时文件")
                contentResolver.openOutputStream(part.uri, "wa")?.use { out ->
                    conn.inputStream.use { input ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); have += n
                            reportProgress(id, have, total)
                        }
                    }
                }
                retries = 0
                if (conn.responseCode == 200 && have >= total) break
            } catch (e: Exception) {
                if (++retries > 10) throw e
                have = dir.findFile(tmpName)?.length() ?: have
                Thread.sleep(1500)
            }
        }
        dir.findFile(name)?.delete()
        val part = dir.findFile(tmpName) ?: error("下载未完成")
        require(part.renameTo(name)) { "重命名失败" }
        return JSONObject().put("saved_on_phone", "$dirPath/$name")
            .put("size", total).put("resumable", true)
    }

    private fun mkdir(path: String, name: String): JSONObject {
        val dir = resolve(path) ?: error("路径不存在")
        val made = dir.createDirectory(name) ?: error("创建失败（可能已存在）")
        return JSONObject().put("created", made.name)
    }

    // ---------------- 压缩 / 解压缩 ----------------
    private fun compressRemote(path: String, format: String = "zip"): JSONObject {
        val src = resolve(path) ?: error("路径不存在：$path")
        val parent = if (path.trimEnd('/').contains('/'))
            resolve(path.trimEnd('/').substringBeforeLast('/')) else requireRoot()
        val fmt = if (format in listOf("zip","tar","tar.gz","tar.bz2","tar.xz","iso")) format else "zip"
        val zipName = (src.name ?: "archive") + "." + fmt
        parent?.findFile(zipName)?.delete()
        val out = parent?.createFile("application/octet-stream", zipName) ?: error("无法创建压缩包")
        val n = contentResolver.openOutputStream(out.uri)?.use {
            when (fmt) {
                "zip" -> ZipUtil.compress(this, src, it)
                "iso" -> IsoUtil.compressIso(this, src, it, src.name ?: "XIAOHAN")
                else -> ArchiveUtil.compressTar(this, src, it, fmt)
            }
        } ?: error("无法写入压缩包")
        return JSONObject().put("zip", zipName).put("format", fmt).put("files", n)
    }

    private fun decompressRemote(path: String): JSONObject {
        val src = resolve(path) ?: error("压缩包不存在：$path")
        val fmt = ArchiveUtil.formatOf(src.name ?: "") ?: error("不支持的格式（支持 ZIP/TAR/TAR.GZ/TAR.BZ2/TAR.XZ/RAR解压/ISO）")
        val destName = (src.name ?: "unzipped").replace(Regex("(?i)\\.(tar\\.gz|tar\\.bz2|tar\\.xz|tgz|tbz2|txz|tar|zip|rar|iso)$"), "")
        val parent = if (path.trimEnd('/').contains('/'))
            resolve(path.trimEnd('/').substringBeforeLast('/')) else requireRoot()
        val dest = parent?.createDirectory(destName) ?: error("无法创建解压文件夹")
        val n = contentResolver.openInputStream(src.uri)?.use {
            when (fmt) {
                "zip" -> ZipUtil.decompress(this, it, dest)
                "rar" -> ArchiveUtil.decompressRar(this, it, dest)
                "iso" -> IsoUtil.decompressIso(this, it, dest)
                else -> ArchiveUtil.decompressTar(this, it, dest, fmt)
            }
        } ?: error("无法读取压缩包")
        return JSONObject().put("folder", destName).put("files", n)
    }

    private fun compressRoot(format: String = "zip") {
        val r = root ?: run { say("先选择授权文件夹"); return }
        thread {
            try {
                val parent = r.parentFile ?: r
                val zipName = (r.name ?: "archive") + "." + format
                parent.findFile(zipName)?.delete()
                val out = parent.createFile("application/octet-stream", zipName)
                    ?: error("无法创建压缩包")
                val n = contentResolver.openOutputStream(out.uri)?.use {
                    when (format) {
                        "zip" -> ZipUtil.compress(this, r, it)
                        "iso" -> IsoUtil.compressIso(this, r, it, r.name ?: "XIAOHAN")
                        else -> ArchiveUtil.compressTar(this, r, it, format)
                    }
                } ?: 0
                say("✅ 已压缩 $n 个文件为 $zipName（在授权文件夹上级目录）")
            } catch (e: Exception) { say("压缩失败：" + e.message) }
        }
    }

    // ---------------- 屏幕 / 操作 ----------------
    private fun askScreen() {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_SCREEN)
    }

    private fun startScreen(data: Intent) {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        projection = mgr.getMediaProjection(RESULT_OK, data)
        val metrics = DisplayMetrics().also { @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(it) }
        val w = metrics.widthPixels / 2; val h = metrics.heightPixels / 2
        imageReader = ImageReader.newInstance(w, h,
            android.graphics.PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection?.createVirtualDisplay("xiaohan-screen", w, h,
            metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null)
        screenOn = true
        say("✅ 屏幕查看已开启，PC 可看到画面。停止请点断开或 PC 点停止。")
        thread {
            while (screenOn && token.isNotEmpty()) {
                try {
                    val image = imageReader?.acquireLatestImage()
                    if (image != null) {
                        val plane = image.planes[0]
                        val bmp = Bitmap.createBitmap(
                            plane.rowStride / plane.pixelStride, image.height,
                            Bitmap.Config.ARGB_8888)
                        bmp.copyPixelsFromBuffer(plane.buffer)
                        val cropped = Bitmap.createBitmap(bmp, 0, 0, w, h)
                        val out = ByteArrayOutputStream()
                        cropped.compress(Bitmap.CompressFormat.JPEG, 65, out)
                        http("POST", "/api/phone/frame", out.toByteArray(), "image/jpeg")
                        image.close()
                    }
                } catch (_: Exception) { }
                Thread.sleep(800)
            }
        }
    }

    private fun stopScreen() {
        screenOn = false
        virtualDisplay?.release(); virtualDisplay = null
        projection?.stop(); projection = null
        imageReader?.close(); imageReader = null
    }

    private fun screenSize(): Pair<Float, Float> {
        val m = DisplayMetrics().also { @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(it) }
        return m.widthPixels.toFloat() to m.heightPixels.toFloat()
    }

    private fun tap(nx: Double, ny: Double): JSONObject {
        val svc = SyncAccessibilityService.instance
            ?: error("未开启无障碍同步操作，请在手机设置开启")
        val (w, h) = screenSize()
        return JSONObject().put("tapped", svc.tap((nx * w).toFloat(), (ny * h).toFloat()))
    }

    private fun swipe(args: JSONObject): JSONObject {
        val svc = SyncAccessibilityService.instance
            ?: error("未开启无障碍同步操作，请在手机设置开启")
        val (w, h) = screenSize()
        return JSONObject().put("swiped", svc.swipe(
            (args.getDouble("x1") * w).toFloat(), (args.getDouble("y1") * h).toFloat(),
            (args.getDouble("x2") * w).toFloat(), (args.getDouble("y2") * h).toFloat()))
    }

    @Deprecated("startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val scan = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (scan?.contents != null) {
            val uri = Uri.parse(scan.contents)
            val code = uri.getQueryParameter("code") ?: ""
            urlInput.setText("${uri.scheme}://${uri.authority}")
            codeInput.setText(code)
            say("已扫码，点「同意连接 PC」确认连接。")
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_TREE -> data.data?.let { uri ->
                contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                root = DocumentFile.fromTreeUri(this, uri)
                getSharedPreferences("phone", MODE_PRIVATE).edit()
                    .putString("rootUri", uri.toString()).apply()
                say("✅ 已授权文件夹：${root?.name}。PC 只能管理这里面的文件。")
            }
            REQ_SCREEN -> startScreen(data)
            REQ_ZIP -> data.data?.let { uri ->
                val dest = root ?: run { say("先选择授权文件夹作为解压目标"); return }
                thread {
                    try {
                        var displayName = ""
                        contentResolver.query(uri, null, null, null, null)?.use { c ->
                            if (c.moveToFirst()) {
                                val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (i >= 0) displayName = c.getString(i) ?: ""
                            }
                        }
                        val fmt = ArchiveUtil.formatOf(displayName)
                            ?: error("不支持的格式（支持 ZIP/TAR/TAR.GZ/TAR.BZ2/TAR.XZ/RAR解压/ISO）")
                        val n = contentResolver.openInputStream(uri)?.use {
                            when (fmt) {
                                "zip" -> ZipUtil.decompress(this, it, dest)
                                "rar" -> ArchiveUtil.decompressRar(this, it, dest)
                                "iso" -> IsoUtil.decompressIso(this, it, dest)
                "iso" -> IsoUtil.decompressIso(this, it, dest)
                                else -> ArchiveUtil.decompressTar(this, it, dest, fmt)
                            }
                        } ?: 0
                        say("✅ 已解压 $n 个文件到授权文件夹")
                    } catch (e: Exception) { say("解压失败：" + e.message) }
                }
            }
            REQ_IMG_ENC -> data.data?.let { uri ->
                val dest = root ?: run { say("先选择授权文件夹"); return }
                val pwd = imgPwdInput.text.toString()
                thread {
                    try {
                        var displayName = "文件"
                        contentResolver.query(uri, null, null, null, null)?.use { c ->
                            if (c.moveToFirst()) {
                                val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (i >= 0) displayName = c.getString(i) ?: displayName
                            }
                        }
                        val bytes = contentResolver.openInputStream(uri)?.readBytes()
                            ?: error("读不到所选文件")
                        val png = FileImgUtil.fileToImage(displayName, bytes, pwd)
                        val out = dest.createFile("image/png", "$displayName.png")
                            ?: error("无法在授权文件夹创建图片")
                        contentResolver.openOutputStream(out.uri)?.use { it.write(png) }
                        say("🖼 已生成图片 $displayName.png 存到授权文件夹。⚠️ 原样保存传输，勿压缩/改尺寸。")
                    } catch (e: Exception) { say("文件转图片失败：" + e.message) }
                }
            }
            REQ_IMG_DEC -> data.data?.let { uri ->
                val dest = root ?: run { say("先选择授权文件夹"); return }
                val pwd = imgPwdInput.text.toString()
                thread {
                    try {
                        val bytes = contentResolver.openInputStream(uri)?.readBytes()
                            ?: error("读不到所选图片")
                        val (name, plain) = FileImgUtil.imageToFile(bytes, pwd)
                        val out = dest.createFile("application/octet-stream", name)
                            ?: error("无法在授权文件夹创建文件")
                        contentResolver.openOutputStream(out.uri)?.use { it.write(plain) }
                        say("🖼 已从图片解密还原「$name」到授权文件夹")
                    } catch (e: Exception) { say("图片转文件失败：" + e.message) }
                }
            }
        }
    }


    /** 手机控制电脑：看 PC 屏幕，点画面=点鼠标，可打字/按键。PC 未授权会明说。 */
    @Volatile private var pcViewOn = false
    private fun pcControlScreen() {
        if (token.isEmpty()) { say("先连接 PC"); return }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        val img = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 900)
            scaleType = ImageView.ScaleType.FIT_CENTER }
        val hint = TextView(this).apply {
            text = "点画面任意位置 = 在电脑对应位置点鼠标。PC 需勾选「允许手机控制电脑」。" }
        val typeInput = EditText(this).apply { hint = "输入要打到电脑的文字" }
        fun pcCmd(action: String, args: JSONObject) {
            thread {
                try {
                    val body = JSONObject().put("action", action).put("args", args).toString()
                    val r = JSONObject(http("POST", "/api/phone/pc-command",
                        body.toByteArray(), "application/json"))
                    if (!r.optBoolean("ok")) ui.post { hint.text = r.optString("error") }
                } catch (e: Exception) { ui.post { hint.text = "控制失败：" + e.message } }
            }
        }
        img.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP) {
                pcCmd("click", JSONObject()
                    .put("x", (e.x / v.width).toDouble())
                    .put("y", (e.y / v.height).toDouble()))
            }
            true
        }
        col.addView(hint); col.addView(img); col.addView(typeInput)
        col.addView(Button(this).apply { text = "把文字打到电脑"
            setOnClickListener { pcCmd("type",
                JSONObject().put("text", typeInput.text.toString())) } })
        val row = LinearLayout(this)
        listOf("回车" to "enter", "Esc" to "esc", "退格" to "backspace",
               "Win键" to "win").forEach { (label, key) ->
            row.addView(Button(this).apply { text = label
                setOnClickListener { pcCmd("key", JSONObject().put("name", key)) } })
        }
        col.addView(row)
        col.addView(Button(this).apply { text = "返回（停止看电脑屏幕）"
            setOnClickListener { pcViewOn = false; recreate() } })
        setContentView(ScrollView(this).apply { addView(col) })
        pcViewOn = true
        thread {
            while (pcViewOn && token.isNotEmpty()) {
                try {
                    val conn = URL("$server/api/phone/pc-frame")
                        .openConnection() as HttpURLConnection
                    conn.setRequestProperty("X-Device-Token", token)
                    if (conn.responseCode == 200) {
                        val bmp = BitmapFactory.decodeStream(conn.inputStream)
                        ui.post { img.setImageBitmap(bmp) }
                    } else {
                        val err = conn.errorStream?.bufferedReader()?.readText() ?: ""
                        ui.post { hint.text = JSONObject(err).optString("error", err) }
                        Thread.sleep(2000)
                    }
                } catch (_: Exception) { }
                Thread.sleep(700)
            }
        }
    }

    companion object { const val REQ_TREE = 11; const val REQ_SCREEN = 12; const val REQ_ZIP = 13; const val REQ_IMG_ENC = 14; const val REQ_IMG_DEC = 15 }
}
