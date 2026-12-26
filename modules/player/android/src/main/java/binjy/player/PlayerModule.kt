package binjy.player

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.CaptioningManager
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView
import kotlin.concurrent.thread

/** The only part of the app that isn't TypeScript: it puts ExoPlayer on the screen, does what Binjy's page asks, and tells it what happens. */
class PlayerModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("BinjyPlayer")

    AsyncFunction("full") { on: Boolean ->
      appContext.currentActivity?.window?.let {
        val bars = WindowCompat.getInsetsController(it, it.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
      }
      Unit
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("near") { promise: Promise ->
      thread { runCatching { near(appContext.reactContext!!) }.fold({ promise.resolve(it) }, { promise.resolve(emptyList<Any>()) }) }
      Unit
    }

    View(FilmView::class) {
      Events("onHeard")
      AsyncFunction("load") { view: FilmView, url: String, start: Double, audio: Int, sub: Int -> view.load(url, start, audio, sub) }
      AsyncFunction("stop") { view: FilmView -> view.stop() }
      AsyncFunction("set") { view: FilmView, name: String, value: Double -> view.set(name, value) }
      OnViewDestroys { view: FilmView -> view.stop() }
    }
  }
}

@OptIn(UnstableApi::class)
class FilmView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
  override val shouldUseAndroidLayout = true
  private val onHeard by EventDispatcher<Map<String, Any?>>()
  private val screen = PlayerView(context).apply {
    useController = false
    isFocusable = false   // the remote belongs to the page on top
    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    visibility = View.GONE
    setBackgroundColor(Color.BLACK)
    // White with a black edge, like everywhere else in Binjy, unless someone chose a look for captions in Android's own settings.
    if (context.getSystemService(CaptioningManager::class.java)?.isEnabled != true)
      subtitleView?.setStyle(CaptionStyleCompat(Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null))
  }
  private var film: ExoPlayer? = null
  private var paused = true
  private var speed = 1f
  private var volume = 1f
  private var muted = false
  private var opened = false    // the page has heard that the film is there
  private var skipping = false  // from a skip until its picture is there
  private val clock = Handler(Looper.getMainLooper())
  private var ticks = 0

  init { addView(screen, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }

  private fun tell(name: String, data: Any? = null) = onHeard(mapOf("name" to name, "data" to data))
  private fun fail(why: String) { stop(); tell("failed", why) }

  fun stop() {
    clock.removeCallbacksAndMessages(null)
    screen.player = null
    screen.visibility = View.GONE
    screen.keepScreenOn = false
    film?.release()
    film = null
  }

  /** Tracks count from 1 within their kind, as they are in the file. 0 is none. */
  fun load(url: String, start: Double, audio: Int, sub: Int) {
    stop()
    opened = false; skipping = false
    val own = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
      .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultHttpDataSource.Factory().setUserAgent("Binjy").setAllowCrossProtocolRedirects(true)))
      .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
      .setHandleAudioBecomingNoisy(true)
      .build()
    film = own
    own.trackSelectionParameters = own.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    own.addListener(Heard(own, audio, sub))
    own.addAnalyticsListener(object : AnalyticsListener {
      override fun onAudioTrackInitialized(at: AnalyticsListener.EventTime, sound: AudioSink.AudioTrackConfig) =
        tell("audio-out-params", mapOf("format" to if (Util.isEncodingLinearPcm(sound.encoding)) "pcm" else "spdif", "channel-count" to Integer.bitCount(sound.channelConfig)))
    })
    screen.visibility = View.VISIBLE
    screen.player = own
    own.setPlaybackSpeed(speed)
    own.volume = if (muted) 0f else volume
    own.playWhenReady = !paused
    own.setMediaItem(MediaItem.fromUri(url), (start * 1000).toLong())
    own.prepare()
    tick()
  }

  fun set(name: String, value: Double) {
    when (name) {
      "pause" -> { paused = value != 0.0; film?.playWhenReady = !paused }
      "speed" -> { speed = value.toFloat().coerceIn(.1f, 8f); film?.setPlaybackSpeed(speed) }
      "volume" -> volume = value.toFloat().coerceIn(0f, 1f)
      "mute" -> muted = value != 0.0
      "time" -> film?.let { skipping = true; it.seekTo((value * 1000).toLong()) }
    }
    film?.volume = if (muted) 0f else volume
  }

  /** The page runs its own clock in between, so rooms stay in step. */
  private fun tick() {
    val own = film ?: return
    if (own.playbackState == Player.STATE_READY && !skipping) tell("time-pos", own.currentPosition / 1000.0)
    tell("demuxer-cache-time", own.bufferedPosition / 1000.0)
    if (ticks++ % 8 == 0) {
      tell("frame-drop-count", own.videoDecoderCounters?.droppedBufferCount ?: 0)
      tell("screen-hz", display?.refreshRate?.let { Math.round(it) })
    }
    clock.postDelayed(::tick, 250)
  }

  private inner class Heard(private val own: ExoPlayer, private val audio: Int, private val sub: Int) : Player.Listener {
    private var settled = false

    override fun onTracksChanged(tracks: Tracks) {
      if (settled || tracks.isEmpty) return
      settled = true
      val kind = { type: Int -> tracks.groups.filter { it.type == type } }
      val picture = kind(C.TRACK_TYPE_VIDEO).firstOrNull()
      val sound = kind(C.TRACK_TYPE_AUDIO).getOrNull(audio - 1)
      val words = kind(C.TRACK_TYPE_TEXT).getOrNull(sub - 1)
      // ExoPlayer would go on without the part it can't play: a film without sound. The page has another player for that.
      for ((name, wanted, group) in listOf(Triple("picture", true, picture), Triple("sound", audio > 0, sound), Triple("subtitles", sub > 0, words)))
        if (wanted && group?.isSupported(true) != true) return fail("$name ${group?.getTrackFormat(0)?.sampleMimeType ?: "missing"}")
      val choice = own.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, words == null)
      for (group in listOfNotNull(sound, words)) choice.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
      own.trackSelectionParameters = choice.build()

      val format = picture!!.getTrackFormat(0)
      val gamma = when (format.colorInfo?.colorTransfer) { C.COLOR_TRANSFER_ST2084 -> "pq"; C.COLOR_TRANSFER_HLG -> "hlg"; else -> "bt.1886" }
      val dolby = format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
      tell("video-params", mapOf("w" to format.width, "h" to format.height, "gamma" to if (dolby) "pq" else gamma, "colormatrix" to if (dolby) "dolbyvision" else ""))
      tell("video-target-params", mapOf("gamma" to if (display?.isHdr == true && (dolby || gamma != "bt.1886")) "pq" else "bt.1886"))
      if (format.frameRate > 0) tell("container-fps", format.frameRate.toDouble())
      tell("audio-codec-name", sound?.getTrackFormat(0)?.sampleMimeType?.substringAfter("/"))
    }

    override fun onPlaybackStateChanged(state: Int) {
      if (film !== own) return
      when (state) {
        Player.STATE_READY -> {
          val first = !opened
          if (first) { opened = true; tell("duration", if (own.duration == C.TIME_UNSET) null else own.duration / 1000.0); tell("loaded") }
          if (first || skipping) { skipping = false; tell("ready") } else tell("paused-for-cache", false)
        }
        Player.STATE_BUFFERING -> if (opened && !skipping) tell("paused-for-cache", true)
        Player.STATE_ENDED -> tell("eof-reached", true)
      }
    }

    override fun onIsPlayingChanged(on: Boolean) { screen.keepScreenOn = on }

    // Another app took the sound, or the headphones came out.
    override fun onPlayWhenReadyChanged(on: Boolean, why: Int) {
      if (!on && (why == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || why == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) { paused = true; tell("pause", true) }
    }

    override fun onPlayerError(e: PlaybackException) = fail((if (e.errorCode in 2000..2999) "network " else "") + e.errorCodeName)
  }
}
