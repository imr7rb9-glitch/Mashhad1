package com.mashhad.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** One player shared by the screen and the background service. */
@OptIn(UnstableApi::class)
object Playback {
    private var player: ExoPlayer? = null
    fun get(context: Context): ExoPlayer = player ?: ExoPlayer.Builder(context.applicationContext)
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .setHandleAudioBecomingNoisy(true)
        .setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build().also { player = it }
    fun release() {
        player?.release()
        player = null
    }
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, Playback.get(this)).build().also { addSession(it) }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        session?.release()
        session = null
        Playback.release()
        super.onDestroy()
    }
}
