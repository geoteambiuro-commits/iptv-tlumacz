package pl.iptvtlumacz

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Gemini Live API — strumieniowe tłumaczenie przez WebSocket.
 *
 * Dwa tryby:
 *  SUBTITLES — model gemini-4-live, audio wejściowe → polski TEKST (napisy).
 *              Tanio (~0,005 USD/min) i szybko (~1 s).
 *  VOICE     — model gemini-4-live-translate, audio → polskie AUDIO (lektor na żywo)
 *              plus transkrypcja. Drożej (~0,037 USD/min), start ~1,8 s.
 *
 * Audio wysyłamy w porcjach po 100 ms jako PCM 16-bit 16 kHz (zalecenie Google).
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

    private val model = when (mode) {
        Mode.SUBTITLES -> "gemini-4-live"
        Mode.VOICE -> "gemini-4-live-translate"
    }

    fun connect() {
        if (apiKey.isBlank()) {
            onStatus("Uzupełnij klucz Gemini w ustawieniach"); return
        }
        closed = false
        val req = Request.Builder().url("$HOST?key=$apiKey").build()
        ws = http.newWebSocket(req, object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupMessage().toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
                handle(bytes.utf8())

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ready = false
                if (!closed) onStatus("Gemini: ${t.message ?: "błąd połączenia"}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                ready = false
                if (!closed && reason.isNotBlank()) onStatus("Gemini: $reason")
            }
        })
        if (mode == Mode.VOICE) startTrack()
    }

    private fun setupMessage(): JSONObject {
        val setup = JSONObject().put("model", "models/$model")
        if (mode == Mode.SUBTITLES) {
            val srcName = LANG_NAMES[srcLang] ?: "obcy"
            setup.put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("TEXT"))
                .put("temperature", 0.2))
            val instr =
                "Słyszysz ścieżkę dźwiękową programu telewizyjnego w języku ($srcName). " +
                "Na bieżąco podawaj WYŁĄCZNIE polskie tłumaczenie wypowiadanych kwestii, " +
                "jako gotowe napisy: krótkimi, naturalnymi zdaniami, bez komentarzy, " +
                "bez opisu dźwięków i bez cudzysłowów. Nie powtarzaj tego, co już " +
                "przetłumaczyłeś. Pomijaj muzykę i dźwięki tła."
            setup.put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", instr))))
        } else {
            // Tryb lektora: natywne tłumaczenie mowa→mowa + transkrypcje obu stron
            val tc = JSONObject().put("targetLanguage", "pl-PL")
            if (srcLang != "auto") tc.put("sourceLanguage", bcp47(srcLang))
            setup.put("translationConfig", tc)
            setup.put("inputAudioTranscription", JSONObject())
            setup.put("outputAudioTranscription", JSONObject())
        }
        return JSONObject().put("setup", setup)
    }

    private fun bcp47(code: String) = when (code) {
        "de" -> "de-DE"; "it" -> "it-IT"; "en" -> "en-US"
        "fr" -> "fr-FR"; "es" -> "es-ES"; "pt" -> "pt-PT"
        "nl" -> "nl-NL"; "tr" -> "tr-TR"; "ru" -> "ru-RU"
        "uk" -> "uk-UA"; "cs" -> "cs-CZ"; "sk" -> "sk-SK"
        else -> code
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
            .put("mediaChunks", JSONArray().put(JSONObject()
                .put("mimeType", "audio/pcm;rate=$IN_RATE")
                .put("data", b64))))
        runCatching { sock.send(msg.toString()) }
    }

    private val lastText = StringBuilder()

    private fun handle(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return

        if (json.has("setupComplete")) {
            ready = true
            return
        }
        val sc = json.optJSONObject("serverContent") ?: return

        // Transkrypcja oryginału (tryb lektora)
        sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }
            ?.let { origBuf.append(it) }

        // Tekst tłumaczenia: z modelTurn (napisy) lub outputTranscription (lektor)
        sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                p.optString("text").takeIf { it.isNotBlank() }?.let { lastText.append(it) }
                // Audio lektora
                p.optJSONObject("inlineData")?.let { d ->
                    if (d.optString("mimeType").startsWith("audio/")) {
                        val pcm = runCatching {
                            Base64.decode(d.optString("data"), Base64.DEFAULT)
                        }.getOrNull()
                        if (pcm != null && pcm.isNotEmpty()) playVoice(pcm)
                    }
                }
            }
        }
        sc.optJSONObject("outputTranscription")?.optString("text")
            ?.takeIf { it.isNotBlank() }?.let { lastText.append(it) }

        // Koniec wypowiedzi → pokaż napis
        val done = sc.optBoolean("turnComplete") || sc.optBoolean("generationComplete")
        if (done || lastText.length > 120) {
            val pl = lastText.toString().trim()
            val orig = origBuf.toString().trim()
            lastText.setLength(0); origBuf.setLength(0)
            if (pl.length > 1 && pl.lowercase() !in HALLUCINATIONS)
                onSubtitle(orig, pl)
        }
    }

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
        lastText.setLength(0); origBuf.setLength(0)
    }
}
