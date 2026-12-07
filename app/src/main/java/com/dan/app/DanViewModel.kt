package com.dan.app

import android.app.Application
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class DanViewModel(private val app: Application) : AndroidViewModel(app) {

    var url by mutableStateOf("")
    var status by mutableStateOf("در حال آماده‌سازی موتور...")
    var progress by mutableStateOf(0f)
    var busy by mutableStateOf(true)

    private var ready = false
    private var lastError = ""

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                ready = true
                status = "آماده است. لینک یوتیوب را بچسبان."
            } catch (e: Exception) {
                status = "❌ خطا در راه‌اندازی: ${e.message}"
            }
            busy = false
        }
    }

    fun download(audio: Boolean) {
        val link = url.trim()
        if (!ready || busy) return
        if (!(link.contains("youtube.com") || link.contains("youtu.be"))) {
            status = "فقط لینک یوتیوب پذیرفته می‌شود."
            return
        }
        busy = true
        progress = 0f
        viewModelScope.launch(Dispatchers.IO) {
            var ok = runDownload(link, audio)
            // YouTube changes often; most extraction errors are fixed by updating yt-dlp.
            if (!ok && needsUpdate(lastError)) {
                status = "در حال آپدیت موتور و تلاش دوباره..."
                updateEngineInternal()
                progress = 0f
                ok = runDownload(link, audio)
            }
            busy = false
        }
    }

    fun updateEngine() {
        if (busy) return
        busy = true
        viewModelScope.launch(Dispatchers.IO) {
            status = "در حال آپدیت موتور..."
            status = updateEngineInternal()
            busy = false
        }
    }

    private fun updateEngineInternal(): String = try {
        val r = YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE)
        if (r == YoutubeDL.UpdateStatus.DONE) "✅ موتور آپدیت شد" else "موتور از قبل آخرین نسخه است"
    } catch (e: Exception) {
        "❌ آپدیت نشد: ${e.message}"
    }

    private fun runDownload(link: String, audio: Boolean): Boolean {
        val tmp = File(app.getExternalFilesDir(null), "tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        return try {
            status = "در حال دانلود..."
            val req = YoutubeDLRequest(link)
            req.addOption("--no-playlist")
            req.addOption("-o", tmp.absolutePath + "/%(title).80s.%(ext)s")
            if (audio) {
                req.addOption("-x")
                req.addOption("--audio-format", "mp3")
                req.addOption("--audio-quality", "0")
            } else {
                req.addOption("-f", "bv*[height<=720]+ba/b")
                req.addOption("--merge-output-format", "mp4")
            }
            YoutubeDL.getInstance().execute(req, "dan-download") { p, _, _ ->
                progress = p.coerceAtLeast(0f) / 100f
            }

            status = "در حال ذخیره..."
            val okExt = setOf("mp3", "mp4", "m4a", "webm", "opus", "mkv")
            val saved = tmp.listFiles().orEmpty()
                .filter { it.extension.lowercase() in okExt }
                .count { saveToDownloads(it) }
            tmp.deleteRecursively()

            if (saved > 0) {
                progress = 1f
                status = "✅ ذخیره شد: Downloads/Dan"
                true
            } else {
                lastError = "no output file"
                status = "❌ فایلی ساخته نشد"
                false
            }
        } catch (e: Exception) {
            lastError = e.message ?: ""
            status = friendlyError(lastError)
            false
        }
    }

    private fun saveToDownloads(file: File): Boolean {
        val mime = when (file.extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus" -> "audio/ogg"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Dan")
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
        } ?: return false
        return true
    }

    private fun needsUpdate(msg: String): Boolean {
        val m = msg.lowercase()
        return "unable to extract" in m || "http error 403" in m ||
            "nsig" in m || "signature" in m || "player response" in m
    }

    private fun friendlyError(msg: String): String {
        val m = msg.lowercase()
        val short = msg.lines().firstOrNull { it.contains("ERROR") } ?: msg.take(200)
        return when {
            "sign in" in m || "confirm you" in m ->
                "❌ یوتیوب تایید هویت خواست. موتور را آپدیت کن و کمی بعد دوباره امتحان کن.\n$short"
            "private" in m || "unavailable" in m ->
                "❌ این ویدیو خصوصی است یا در دسترس نیست."
            "unable to resolve" in m || "network" in m ->
                "❌ اینترنت قطع است."
            else -> "❌ خطا: $short"
        }
    }
}
