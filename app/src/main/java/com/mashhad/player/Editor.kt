package com.mashhad.player

import android.app.AlertDialog
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.*
import java.io.File

fun ComponentActivity.say(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

fun ComponentActivity.trimDialog(uri: Uri, done: () -> Unit) {
    fun field(label: String) = EditText(this).apply {
        hint = label
        inputType = InputType.TYPE_CLASS_NUMBER
    }
    val from = field("من (ثانية)")
    val to = field("إلى (ثانية)")
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.addView(from)
    box.addView(to)
    AlertDialog.Builder(this).setTitle("قص الفيديو").setView(box)
        .setPositiveButton("حفظ") { _, _ ->
            val start = from.text.toString().toLongOrNull() ?: 0L
            val end = to.text.toString().toLongOrNull() ?: 0L
            if (end > start) export(uri, start * 1000, end * 1000, false, 0f, done)
            else say("النهاية لازم تكون بعد البداية")
        }.setNegativeButton("إلغاء", null).show()
}

private var exporting = false

/** Writes an edited copy to Movies/Mashhad; the original is never changed. */
@OptIn(UnstableApi::class)
fun ComponentActivity.export(uri: Uri, startMs: Long, endMs: Long, mute: Boolean, degrees: Float, done: () -> Unit) {
    if (Build.VERSION.SDK_INT < 29) { say("التعديل بدو أندرويد 10 أو أحدث"); return }
    if (exporting) { say("في تعديل شغال، استنى"); return }
    val item = MediaItem.Builder().setUri(uri)
    if (endMs > 0) item.setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()
    )
    val edited = EditedMediaItem.Builder(item.build()).setRemoveAudio(mute)
    if (degrees != 0f) edited.setEffects(
        Effects(listOf(), listOf(ScaleAndRotateTransformation.Builder().setRotationDegrees(degrees).build()))
    )
    val temp = File(cacheDir, "edit_${System.currentTimeMillis()}.mp4")
    val listener = object : Transformer.Listener {
        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
            exporting = false
            val values = ContentValues()
            values.put(MediaStore.Video.Media.DISPLAY_NAME, temp.name)
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            values.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Mashhad")
            val saved = runCatching {
                val target = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(target)!!.use { out -> temp.inputStream().use { it.copyTo(out) } }
            }.isSuccess
            temp.delete()
            say(if (saved) "انحفظت النسخة بمجلد Mashhad" else "ما قدرت أحفظ الملف")
            done()
        }
        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
            exporting = false
            temp.delete()
            say("فشل التعديل")
        }
    }
    exporting = true
    say("جاري الحفظ، خلي التطبيق مفتوح")
    Transformer.Builder(this).addListener(listener).build().start(edited.build(), temp.absolutePath)
}
