package pl.iptvtlumacz

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class EngineConfig(
    val lang: String,           // "auto" lub kod języka
    val geminiKey: String,
    val mode: String,           // live = napisy na żywo, cheap = napisy oszczędne, voice = lektor
)

/**
 * Odtwarzacz z podsłuchem dźwięku:
 * ExoPlayer → TeeAudioProcessor → mono 16 kHz → Gemini Live (strumień) → napisy / lektor,
 * albo w trybie oszczędnym → porcje 4 s do Gemini Flash-Lite → napisy.
 */
@OptIn(UnstableApi::class)
class AudioEngine(
    private val context: Context,
    private val config: () -> EngineConfig,
    private val onSubtitle: (orig: String, pl: String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onVoiceActive: (Boolean) -> Unit = {},
) {
    @Volatile private var inRate = 48000
    @Volatile private var inChannels = 2
    @Volatile private var pcm16 = true
    @Volatile private var gemini: GeminiLive? = null
    @Volatile private var cheap: GeminiCheap? = null

    private val sink = object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            inRate = sampleRateHz
            inChannels = channelCount
            pcm16 = encoding == C.ENCODING_PCM_16BIT
            Log.i(GeminiLive.TAG, "Audio: $sampleRateHz Hz, kanały=$channelCount, encoding=$encoding, pcm16=$pcm16")
            if (!pcm16 && (gemini != null || cheap != null))
                onStatus("Tłumaczenie: nieobsługiwany format dźwięku kanału (kod $encoding)")
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            val live = gemini
            val eco = cheap
            if ((live == null && eco == null) || !pcm16) return
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val mono = toMono16k(bytes, inRate, inChannels)
            live?.feed(mono)
            eco?.feed(mono)
        }
    }

    /** userAgent puste = domyślny ExoPlayera (jak dotąd). */
    fun buildPlayer(userAgent: String): ExoPlayer {
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(sink)))
                .build()
        }
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)   // http → https u wielu dostawców IPTV
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        if (userAgent.isNotBlank()) http.setUserAgent(userAgent)
        val media = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(DefaultDataSource.Factory(context, http))
        return ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(media)
            .build()
    }

    fun start() {
        stop()
        val cfg = config()
        if (cfg.geminiKey.isBlank()) {
            onStatus("Dodaj klucz Gemini w Ustawieniach, aby włączyć tłumaczenie")
            return
        }
        if (cfg.mode == "cheap") {
            cheap = GeminiCheap(
                apiKey = cfg.geminiKey,
                srcLang = cfg.lang,
                onSubtitle = onSubtitle,
                onStatus = onStatus,
            ).also { it.connect() }
            return
        }
        gemini = GeminiLive(
            mode = if (cfg.mode == "voice") GeminiLive.Mode.VOICE else GeminiLive.Mode.SUBTITLES,
            apiKey = cfg.geminiKey,
            srcLang = cfg.lang,
            onSubtitle = onSubtitle,
            onStatus = onStatus,
            onVoiceActive = onVoiceActive,
        ).also { it.connect() }
    }

    fun stop() {
        gemini?.close()
        gemini = null
        cheap?.close()
        cheap = null
    }
}

/** PCM 16-bit (przeplot kanałów) → mono 16 kHz. */
fun toMono16k(bytes: ByteArray, rate: Int, channels: Int): ShortArray {
    val ch = channels.coerceAtLeast(1)
    val src = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val frames = src.remaining() / ch
    if (frames == 0) return ShortArray(0)
    val mono = ShortArray(frames)
    for (i in 0 until frames) {
        var sum = 0
        for (c in 0 until ch) sum += src.get(i * ch + c).toInt()
        mono[i] = (sum / ch).toShort()
    }
    if (rate == 16000) return mono
    val outLen = (frames.toLong() * 16000 / rate).toInt()
    val out = ShortArray(outLen)
    val step = rate.toDouble() / 16000.0
    var pos = 0.0
    for (i in 0 until outLen) {
        out[i] = mono[pos.toInt().coerceAtMost(frames - 1)]
        pos += step
    }
    return out
}
