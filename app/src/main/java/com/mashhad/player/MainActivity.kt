package com.mashhad.player

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import kotlin.math.abs
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.util.Size
import java.util.concurrent.Executors
import android.content.ContentUris
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.activity.addCallback
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.RepeatModeUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

data class Video(val uri: Uri, val name: String, val folder: String)

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var bar: LinearLayout
    private lateinit var list: ListView
    private val uris = mutableListOf<Uri>()
    private val prefs by lazy { getSharedPreferences("mashhad", MODE_PRIVATE) }
    private var currentId: String? = null
    private lateinit var top: LinearLayout
    private lateinit var lock: Button
    private lateinit var stage: FrameLayout
    private var all = listOf<Video>()
    private var shown = listOf<Uri>()
    private var folders = listOf<String>()
    private val names = HashMap<Uri, String>()
    private var tab = 0
    private var folder: String? = null
    private var query = ""
    private var locked = false
    private val handler = Handler(Looper.getMainLooper())
    private val sleep = Runnable { player.pause() }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@registerForActivityResult
        keep(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = mutableListOf<Pair<String, Uri>>()
        contentResolver.query(children, arrayOf("document_id", "_display_name", "mime_type"), null, null, null)?.use {
            while (it.moveToNext()) if (it.getString(2).startsWith("video/"))
                found.add(it.getString(1) to DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)))
        }
        add(found.sortedBy { it.first.lowercase() }.map { it.second })
    }

    private fun add(more: List<Uri>) {
        if (more.isEmpty()) return
        val start = uris.size
        uris.addAll(more)
        player.addMediaItems(more.map(::item))
        refresh()
        play(start)
    }

    private val pickVideos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked ->
        if (picked.isEmpty()) return@registerForActivityResult
        picked.forEach(::keep)
        add(picked)
    }

    private val pickSubtitle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { sub ->
        val current = player.currentMediaItem
        if (sub == null || current == null) return@registerForActivityResult
        val type = if (name(sub).endsWith(".vtt", true)) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP
        val config = MediaItem.SubtitleConfiguration.Builder(sub)
            .setMimeType(type).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }.toMutableList()
        val i = player.currentMediaItemIndex
        items[i] = current.buildUpon().setSubtitleConfigurations(listOf(config)).build()
        player.setMediaItems(items, i, player.currentPosition)
        player.prepare()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = Playback.get(this)
        startService(Intent(this, PlaybackService::class.java))
        view = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
            setShowSubtitleButton(true)
            setRepeatToggleModes(RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE or RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL)
        }
        view.player = player
        gestures()

        val search = SearchView(this).apply {
            queryHint = "بحث عن فيديو"
            setIconifiedByDefault(false)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(text: String?) = true
                override fun onQueryTextChange(text: String?): Boolean {
                    this@MainActivity.query = text.orEmpty()
                    if (::list.isInitialized) render()
                    return true
                }
            })
        }
        val tabs = LinearLayout(this)
        listOf("الكل", "المجلدات", "المفضلة", "الأخيرة").forEachIndexed { i, label ->
            tabs.addView(button(label) { tab = i; folder = null; render() })
        }
        val actions = LinearLayout(this).apply {
            addView(button("فتح ملف") { pickVideos.launch(arrayOf("video/*")) })
            addView(button("فتح مجلد") { pickFolder.launch(null) })
            addView(button("رابط") { askUrl() })
        }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(search)
            addView(tabs)
            addView(actions)
        }
        lock = small("🔓") {
            locked = !locked
            lock.text = if (locked) "🔒" else "🔓"
            view.useController = !locked
            if (!locked) view.showController()
            overlay(true)
        }
        top = LinearLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(lock)
            addView(small("⟳") {
                requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            })
            addView(small("⋮") { menu() })
        }
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { if (!locked) top.visibility = it })
        stage = FrameLayout(this).apply {
            addView(view)
            addView(this@MainActivity.top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
        }
        list = ListView(this)
        list.setOnItemClickListener { _, _, i, _ ->
            if (tab == 1 && folder == null) {
                folder = folders[i]
                render()
            } else {
                uris.clear()
                uris.addAll(shown)
                player.setMediaItems(uris.map(::item))
                refresh()
                play(i)
            }
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            if (i < shown.size) {
                val id = shown[i].toString()
                val favorites = saved("favorites").toMutableList()
                val added = !favorites.remove(id)
                if (added) favorites.add(id)
                prefs.edit().putString("favorites", favorites.joinToString("\n")).apply()
                toast(if (added) "انضاف للمفضلة" else "انشال من المفضلة")
                render()
            }
            true
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
            stage.visibility = View.GONE
            addView(bar)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        })

        player.addListener(listener)

        prefs.getString("list", "")!!.split("\n").filter { it.isNotEmpty() }.forEach { uris.add(Uri.parse(it)) }
        player.setMediaItems(uris.map(::item))
        refresh()
        open(intent)
        applyOrientation(resources.configuration)
        onBackPressedDispatcher.addCallback(this) {
            if (stage.visibility == View.VISIBLE && !locked) {
                savePosition()
                player.pause()
                stage.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                applyOrientation(resources.configuration)
                render()
            } else if (folder != null) {
                folder = null
                render()
            } else if (!locked) {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) askPermission.launch(permission)
    }

    private val listener = object : Player.Listener {

            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (item?.mediaId == currentId) return
                currentId = item?.mediaId
                remember(currentId)
                val saved = prefs.getLong("pos:$currentId", 0)
                if (saved > 5000) player.seekTo(saved)
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (old.mediaItemIndex != new.mediaItemIndex) old.mediaItem?.let {
                    val end = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                    prefs.edit().putLong("pos:${it.mediaId}", if (end) 0 else old.positionMs).apply()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) prefs.edit().remove("pos:$currentId").apply()
            }
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(this@MainActivity, "تعذّر تشغيل الملف", Toast.LENGTH_SHORT).show()
            }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        val uri = intent.data ?: return
        uris.add(uri)
        player.addMediaItem(item(uri))
        refresh()
        play(uris.lastIndex)
    }

    private fun item(uri: Uri) = MediaItem.Builder().setUri(uri).setMediaId(uri.toString()).build()

    private fun keep(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private fun play(i: Int) {
        savePosition()
        val saved = prefs.getLong("pos:${uris[i]}", 0)
        currentId = uris[i].toString()
        remember(currentId)
        stage.visibility = View.VISIBLE
        applyOrientation(resources.configuration)
        player.seekTo(i, saved)
        player.prepare()
        player.play()
    }

    private fun name(uri: Uri): String = names[uri] ?: runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "فيديو"

    private fun refresh() {
        prefs.edit().putString("list", uris.joinToString("\n")).apply()
        render()
    }

    private val permission = if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_VIDEO"
        else "android.permission.READ_EXTERNAL_STORAGE"
    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) load() else toast("اسمح بالوصول للفيديوهات من إعدادات التطبيق")
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) load()
    }

    private fun load() {
        worker.execute {
            val found = mutableListOf<Video>()
            val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            runCatching {
                contentResolver.query(base, arrayOf("_id", "_display_name", "bucket_display_name"), null, null, "date_added DESC")?.use {
                    while (it.moveToNext()) found.add(
                        Video(ContentUris.withAppendedId(base, it.getLong(0)), it.getString(1) ?: "فيديو", it.getString(2) ?: "أخرى")
                    )
                }
            }
            runOnUiThread {
                all = found
                found.forEach { names[it.uri] = it.name }
                render()
            }
        }
    }

    private fun saved(key: String) = prefs.getString(key, "")!!.split("\n").filter { it.isNotEmpty() }

    private fun remember(id: String?) {
        if (id == null) return
        val recent = listOf(id) + saved("recent").filter { it != id }
        prefs.edit().putString("recent", recent.take(30).joinToString("\n")).apply()
    }

    private fun render() {
        folders = all.map { it.folder }.distinct().sorted()
        val found = when (tab) {
            1 -> all.filter { it.folder == folder }.map { it.uri }
            2 -> saved("favorites").map(Uri::parse)
            3 -> saved("recent").map(Uri::parse)
            else -> all.map { it.uri }
        }
        shown = found.filter { query.isEmpty() || name(it).contains(query, true) }
        list.adapter = if (tab == 1 && folder == null) {
            val rows = folders.map { f -> "📁  $f (${all.count { it.folder == f }})" }
            ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        } else VideoAdapter()
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val thumbs = mutableMapOf<Uri, Bitmap>()

    private inner class VideoAdapter : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, shown.map(::name)) {
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val row = super.getView(position, convert, parent) as TextView
            val uri = shown[position]
            row.tag = uri
            row.compoundDrawablePadding = 24
            fun show(bitmap: Bitmap?) {
                val image = bitmap?.let { BitmapDrawable(resources, it) } ?: ColorDrawable(Color.DKGRAY)
                image.setBounds(0, 0, 192, 108)
                row.setCompoundDrawablesRelative(image, null, null, null)
            }
            show(thumbs[uri])
            if (uri !in thumbs && Build.VERSION.SDK_INT >= 29 && uri.scheme == "content") worker.execute {
                val bitmap = runCatching { contentResolver.loadThumbnail(uri, Size(192, 108), null) }.getOrNull()
                if (bitmap != null) runOnUiThread {
                    thumbs[uri] = bitmap
                    if (row.tag == uri) show(bitmap)
                }
            }
            return row
        }
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }

    private fun small(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(140, -2)
    }

    private fun overlay(show: Boolean) {
        top.visibility = if (show) View.VISIBLE else View.GONE
        for (i in 1 until top.childCount) top.getChildAt(i).visibility = if (locked) View.GONE else View.VISIBLE
    }

    private fun toast(text: String) {
        lastToast?.cancel()
        lastToast = Toast.makeText(this, text, Toast.LENGTH_SHORT).also { it.show() }
    }
    private var lastToast: Toast? = null

    private fun menu() {
        val items = arrayOf("ملف ترجمة", "حجم الترجمة", "مؤقت النوم", "ملء / احتواء", "نافذة عائمة", "تشغيل بالخلفية")
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> pickSubtitle.launch(arrayOf("*/*"))
                1 -> choose(arrayOf("صغير", "وسط", "كبير")) {
                    view.subtitleView?.setFractionalTextSize(floatArrayOf(0.04f, 0.055f, 0.075f)[it])
                }
                2 -> choose(arrayOf("إيقاف المؤقت", "15 دقيقة", "30 دقيقة", "60 دقيقة")) {
                    handler.removeCallbacks(sleep)
                    if (it > 0) handler.postDelayed(sleep, longArrayOf(0, 15, 30, 60)[it] * 60_000)
                }
                3 -> view.resizeMode = if (view.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                4 -> pip()
                5 -> {
                    val on = !prefs.getBoolean("background", false)
                    prefs.edit().putBoolean("background", on).apply()
                    toast(if (on) "التشغيل بالخلفية: مفعّل" else "التشغيل بالخلفية: متوقف")
                }
            }
        }.show()
    }

    private fun choose(options: Array<String>, action: (Int) -> Unit) {
        AlertDialog.Builder(this).setItems(options) { _, i -> action(i) }.show()
    }

    private fun askUrl() {
        val input = EditText(this).apply { hint = "https://" }
        AlertDialog.Builder(this).setTitle("رابط فيديو").setView(input)
            .setPositiveButton("تشغيل") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http")) add(listOf(Uri.parse(url)))
            }.show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun gestures() {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        var mode = 0
        var startPos = 0L
        var startVolume = 0
        var startLight = 0.5f
        var speed = 1f
        var fast = false
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                mode = 0
                startPos = player.currentPosition
                startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                startLight = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) overlay(top.visibility != View.VISIBLE)
                else if (view.isControllerFullyVisible) view.hideController() else view.showController()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!locked) { if (e.x > view.width / 2) player.seekForward() else player.seekBack() }
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (locked || !player.isPlaying) return
                speed = player.playbackParameters.speed
                fast = true
                player.setPlaybackSpeed(2f)
                toast("2×")
            }
            override fun onScroll(a: MotionEvent?, b: MotionEvent, x: Float, y: Float): Boolean {
                if (locked || a == null) return true
                val dx = b.x - a.x
                val dy = a.y - b.y
                if (mode == 0) mode = if (abs(dx) > abs(dy)) 1 else if (a.x > view.width / 2) 2 else 3
                val part = dy / view.height
                if (mode == 1 && player.duration > 0) {
                    val to = (startPos + (dx / view.width * 90_000).toLong()).coerceIn(0, player.duration)
                    player.seekTo(to)
                    toast("%d:%02d".format(to / 60000, to / 1000 % 60))
                } else if (mode == 2) {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val v = (startVolume + (part * max).toInt()).coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                    toast("الصوت ${v * 100 / max}%")
                } else if (mode == 3) {
                    val light = (startLight + part).coerceIn(0.01f, 1f)
                    window.attributes = window.attributes.apply { screenBrightness = light }
                    toast("السطوع ${(light * 100).toInt()}%")
                }
                return true
            }
        })
        view.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            if (fast && (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL)) {
                player.setPlaybackSpeed(speed)
                fast = false
            }
            true
        }
    }

    private fun pip() {
        if (player.isPlaying) enterPictureInPictureMode(PictureInPictureParams.Builder().build())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!prefs.getBoolean("background", false)) pip()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(inPip, config)
        view.useController = !inPip && !locked
        if (inPip) top.visibility = View.GONE
        applyOrientation(config, inPip)
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        applyOrientation(config)
    }

    @Suppress("DEPRECATION")
    private fun applyOrientation(config: Configuration, inPip: Boolean = isInPictureInPictureMode) {
        val full = inPip || (config.orientation == Configuration.ORIENTATION_LANDSCAPE && stage.visibility == View.VISIBLE)
        bar.visibility = if (full) View.GONE else View.VISIBLE
        list.visibility = bar.visibility
        window.decorView.systemUiVisibility = if (full)
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        else 0
    }

    private fun savePosition() {
        val id = player.currentMediaItem?.mediaId ?: return
        if (player.currentPosition > 0 && player.playbackState != Player.STATE_ENDED)
            prefs.edit().putLong("pos:$id", player.currentPosition).apply()
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        if (!prefs.getBoolean("background", false)) player.pause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(sleep)
        savePosition()
        player.removeListener(listener)
        view.player = null
        if (isFinishing) {
            player.pause()
            stopService(Intent(this, PlaybackService::class.java))
        }
        super.onDestroy()
    }
}
