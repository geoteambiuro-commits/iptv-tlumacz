package pl.iptvtlumacz

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Gemini Live API — strumieniowe tłumaczenie przez WebSocket.
 *
 * Oba tryby używają modelu gemini-4-live-translate (mowa → polska mowa + transkrypcja).
 * Modele Live z natywnym dźwiękiem odpowiadają zawsze dźwiękiem (responseModalities
 * musi być AUDIO), a tekst przychodzi jako outputTranscription.
 *  SUBTITLES — pokazujemy tylko transkrypcję tłumaczenia (napisy), dźwięku nie odtwarzamy.
 *  VOICE     — dodatkowo odtwarzamy polski głos (lektor na żywo).
 *
 * Audio wysyłamy w porcjach po 100 ms jako PCM 16-bit 16 kHz (realtimeInput.audio).
 * Diagnostyka: adb logcat -s IptvTlumacz
 */
class GeminiLive(
    private val mode: Mode,
    private val apiKey: String,
    private val srcLang: String,
    private val onSubtitle: (orig: String, pl: String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onVoiceActive: (Boolean) -> Unit = {},
) {
    enum class Mode { SUBTITLES, VOICE }

    companion object {
        const val IN_RATE = 16000
        const val OUT_RATE = 24000          // Live API zwraca audio 24 kHz
        const val CHUNK_MS = 100
        // Napisy pokazujemy całymi fragmentami (bez dopisywania słów do widocznego napisu):
        private const val PAUSE_MS = 700L     // pauza w tłumaczeniu → pokaż to, co jest
        private const val CLAUSE_MIN = 30     // przecinek/średnik po min. tylu znakach → pokaż
        private const val MAX_CHARS = 90      // za długi fragment → tnij na spacji…
        private const val SPLIT_AT = 70       // …przed tym znakiem
        const val TAG = "IptvTlumacz"
        private const val MODEL = "gemini-4-live-translate"
        private const val HOST =
            "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }

    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)   // strumień trwa bez limitu
        .build()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closed = false
    private var track: AudioTrack? = null

    // Bufor na niepełną porcję 100 ms
    private val pending = java.io.ByteArrayOutputStream()
    private val chunkBytes = IN_RATE * 2 * CHUNK_MS / 1000

    @Volatile private var sentChunks = 0L
    @Volatile private var gotTranscript = false

    fun connect() {
        if (apiKey.isBlank()) {
            onStatus("Uzupełnij klucz Gemini w ustawieniach"); return
        }
        closed = false
        sentChunks = 0; gotTranscript = false
        ticker?.shutdownNow()
        ticker = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "napisy").apply { isDaemon = true }
        }.also {
            it.scheduleWithFixedDelay({ runCatching { onTick() } }, 150, 150, TimeUnit.MILLISECONDS)
        }
        Log.i(TAG, "Gemini: łączę, model=$MODEL, tryb=$mode")
        onStatus("Gemini: łączę…")
        val req = Request.Builder().url("$HOST?key=$apiKey").build()
        ws = http.newWebSocket(req, object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "Gemini: połączono (HTTP ${response.code}), wysyłam setup")
                webSocket.send(setupMessage().toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
                handle(bytes.utf8())

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ready = false
                val body = runCatching { response?.body?.string()?.take(400) }.getOrNull()
                Log.e(TAG, "Gemini: błąd połączenia, HTTP ${response?.code}, body=$body", t)
                if (!closed) {
                    val httpInfo = response?.code?.let { " (HTTP $it)" } ?: ""
                    onStatus("Gemini: ${t.message ?: "błąd połączenia"}$httpInfo")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "Gemini: serwer zamyka połączenie, kod=$code, powód=$reason")
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                ready = false
                Log.w(TAG, "Gemini: zamknięto, kod=$code, powód=$reason")
                if (!closed) onStatus("Gemini: rozłączono (kod $code) ${reason.take(150)}")
            }
        })
        if (mode == Mode.VOICE) startTrack()
    }

    /**
     * Setup wg dokumentacji Live API: translationConfig siedzi w generationConfig
     * (pola targetLanguageCode, echoTargetLanguage), transkrypcje na najwyższym poziomie.
     * Język źródłowy model rozpoznaje sam (srcLang nie jest wysyłany).
     */
    private fun setupMessage(): JSONObject {
        val gen = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("translationConfig", JSONObject()
                .put("targetLanguageCode", "pl")
                .put("echoTargetLanguage", false))
        val setup = JSONObject()
            .put("model", "models/$MODEL")
            .put("generationConfig", gen)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
        return JSONObject().put("setup", setup)
    }

    /** Sklejamy strumień w porcje po 100 ms i wysyłamy. */
    fun feed(pcm16k: ShortArray) {
        val sock = ws ?: return
        if (!ready) return
        val bytes = ByteArray(pcm16k.size * 2)
        for (i in pcm16k.indices) {
            bytes[i * 2] = (pcm16k[i].toInt() and 0xFF).toByte()
            bytes[i * 2 + 1] = ((pcm16k[i].toInt() shr 8) and 0xFF).toByte()
        }
        synchronized(pending) {
            pending.write(bytes)
            while (pending.size() >= chunkBytes) {
                val all = pending.toByteArray()
                val chunk = all.copyOfRange(0, chunkBytes)
                pending.reset()
                if (all.size > chunkBytes) pending.write(all, chunkBytes, all.size - chunkBytes)
                sendChunk(sock, chunk)
            }
        }
    }

    private fun sendChunk(sock: WebSocket, chunk: ByteArray) {
        val b64 = Base64.encodeToString(chunk, Base64.NO_WRAP)
        val msg = JSONObject().put("realtimeInput", JSONObject()
            .put("audio", JSONObject()
                .put("mimeType", "audio/pcm;rate=$IN_RATE")
                .put("data", b64)))
        runCatching { sock.send(msg.toString()) }
        sentChunks++
        if (sentChunks == 1L || sentChunks % 600 == 0L)   // co ok. minutę
            Log.d(TAG, "Gemini: wysłano $sentChunks porcji audio (po $CHUNK_MS ms)")
    }

    private val lastText = StringBuilder()

    private fun handle(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return

        if (json.has("setupComplete")) {
            ready = true
            Log.i(TAG, "Gemini: setupComplete, tłumaczenie aktywne")
            onStatus("Tłumaczenie aktywne — napisy pojawią się, gdy ktoś zacznie mówić")
            return
        }
        json.optJSONObject("error")?.let { err ->
            Log.e(TAG, "Gemini: błąd serwera: $err")
            onStatus("Gemini: ${err.optString("message").ifBlank { err.toString() }.take(150)}")
            return
        }
        if (json.has("goAway")) Log.w(TAG, "Gemini: goAway ${json.opt("goAway")}")
        val sc = json.optJSONObject("serverContent") ?: return

        val now = System.currentTimeMillis()

        // Transkrypcja oryginału
        sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }
            ?.let {
                synchronized(bufLock) {
                    if (origBuf.isEmpty()) origStartMs = now
                    origBuf.append(it)
                }
            }

        // Tekst tłumaczenia: z modelTurn (napisy) lub outputTranscription (lektor)
        sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                p.optString("text").takeIf { it.isNotBlank() }?.let {
                    synchronized(bufLock) { lastText.append(it); lastTextMs = now }
                }
                // Audio lektora
                p.optJSONObject("inlineData")?.let { d ->
                    if (d.optString("mimeType").startsWith("audio/")) {
                        val pcm = runCatching {
                            Base64.decode(d.optString("data"), Base64.DEFAULT)
                        }.getOrNull()
                        // Lektor tylko w trybie VOICE; w trybie napisów dźwięk pomijamy
                        if (mode == Mode.VOICE && pcm != null && pcm.isNotEmpty()) playVoice(pcm)
                    }
                }
            }
        }
        sc.optJSONObject("outputTranscription")?.optString("text")
            ?.takeIf { it.isNotBlank() }?.let {
                if (!gotTranscript) { gotTranscript = true; Log.i(TAG, "Gemini: pierwszy tekst tłumaczenia") }
                synchronized(bufLock) {
                    if (lastText.isEmpty() && origStartMs > 0) {
                        // Opóźnienie modelu: od pierwszego słowa oryginału do pierwszego słowa tłumaczenia
                        Log.d(TAG, "Gemini: opóźnienie tłumaczenia ${now - origStartMs} ms")
                    }
                    lastText.append(it)
                    lastTextMs = now
                }
            }

        val done = sc.optBoolean("turnComplete") || sc.optBoolean("generationComplete")
        synchronized(bufLock) {
            val t = lastText.trimEnd()
            when {
                t.isEmpty() -> {}
                done -> emit(lastText.length)
                // koniec zdania
                t.length >= 12 && t.last() in ".!?…" -> emit(lastText.length)
                // koniec członu zdania (przecinek, średnik, dwukropek, myślnik)
                t.length >= CLAUSE_MIN && t.last() in ",;:—" -> emit(lastText.length)
                // bardzo długi fragment bez przecinka: tnij na ostatniej spacji
                lastText.length >= MAX_CHARS -> {
                    val sp = lastText.lastIndexOf(" ", SPLIT_AT)
                    emit(if (sp >= 20) sp else SPLIT_AT)
                }
            }
        }
    }

    /** Co 150 ms: jeśli tłumaczenie ucichło na PAUSE_MS, pokaż zebrany fragment. */
    private fun onTick() {
        synchronized(bufLock) {
            if (lastText.isNotBlank() && System.currentTimeMillis() - lastTextMs >= PAUSE_MS)
                emit(lastText.length)
        }
    }

    /** Pokazuje pierwsze [cut] znaków jako jeden gotowy napis (wołać pod bufLock). */
    private fun emit(cut: Int) {
        val c = cut.coerceIn(0, lastText.length)
        val pl = lastText.substring(0, c).trim()
        lastText.delete(0, c)
        val orig = origBuf.toString().trim()
        origBuf.setLength(0); origStartMs = 0
        if (pl.length > 1 && pl.lowercase() !in HALLUCINATIONS) onSubtitle(orig, pl)
    }

    private val bufLock = Any()
    @Volatile private var lastTextMs = 0L
    private var origStartMs = 0L
    private var ticker: ScheduledExecutorService? = null

    private val origBuf = StringBuilder()

    // ---------- lektor ----------

    private fun startTrack() {
        runCatching {
            val min = AudioTrack.getMinBufferSize(
                OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setBufferSizeInBytes(maxOf(min, OUT_RATE))   // ok. 0,5 s zapasu
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track?.play()
        }
    }

    private var voiceUntil = 0L

    private fun playVoice(pcm: ByteArray) {
        val t = track ?: return
        runCatching { t.write(pcm, 0, pcm.size) }
        // Sygnał do przyciszenia oryginału na czas mówienia lektora
        voiceUntil = System.currentTimeMillis() + (pcm.size * 1000L / (OUT_RATE * 2)) + 400
        onVoiceActive(true)
        Thread {
            while (System.currentTimeMillis() < voiceUntil) Thread.sleep(120)
            onVoiceActive(false)
        }.apply { isDaemon = true }.start()
    }

    fun close() {
        closed = true
        ready = false
        runCatching { ws?.close(1000, null) }
        ws = null
        runCatching { track?.stop(); track?.release() }
        track = null
        synchronized(pending) { pending.reset() }
        ticker?.shutdownNow(); ticker = null
        synchronized(bufLock) { lastText.setLength(0); origBuf.setLength(0) }
    }
}
