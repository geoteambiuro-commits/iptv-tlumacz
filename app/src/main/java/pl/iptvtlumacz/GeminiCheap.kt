package pl.iptvtlumacz

import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Napisy oszczędne: co 4 s porcja dźwięku → Gemini Flash-Lite (zwykłe zapytanie REST)
 * → oryginał + polskie tłumaczenie.
 *
 * W przeciwieństwie do Live API płacimy tylko za wysłane 4 s dźwięku i krótką odpowiedź,
 * więc godzina oglądania kosztuje ułamek ceny trybu na żywo. Cena: napisy pojawiają się
 * z opóźnieniem ok. 4–6 s. Cisza nie jest wysyłana w ogóle.
 */
class GeminiCheap(
    private val apiKey: String,
    private val srcLang: String,
    private val onSubtitle: (orig: String, pl: String) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    companion object {
        private const val RATE = 16000
        private const val CHUNK_SEC = 4
        private const val SILENCE = 130          // średnia amplituda poniżej = cisza
        private const val URL =
            "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent"
        // Od najnowszego; gdy model niedostępny, przechodzimy do kolejnego.
        private val MODELS = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-2.5-flash-lite")
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val buf = ShortArray(RATE * CHUNK_SEC)
    private var fill = 0
    private val chunks = LinkedBlockingQueue<ShortArray>(2)   // pełna kolejka → wypada najstarsza porcja
    @Volatile private var running = false
    private var worker: Thread? = null
    @Volatile private var modelIdx = 0
    @Volatile private var thinkingField = true                 // zostaw thinkingConfig, póki model go przyjmuje
    private val history = ArrayDeque<String>()                 // ostatnie napisy — dla spójności

    fun connect() {
        if (apiKey.isBlank()) { onStatus("Uzupełnij klucz Gemini w ustawieniach"); return }
        running = true
        worker = thread(name = "napisy-oszczedne", isDaemon = true) { loop() }
        Log.i(GeminiLive.TAG, "Napisy oszczędne: start, model=${MODELS[modelIdx]}")
        onStatus("Napisy oszczędne włączone — pojawiają się z opóźnieniem ok. 4–6 s")
    }

    fun feed(pcm16k: ShortArray) {
        if (!running) return
        synchronized(buf) {
            var i = 0
            while (i < pcm16k.size) {
                val n = minOf(pcm16k.size - i, buf.size - fill)
                System.arraycopy(pcm16k, i, buf, fill, n)
                fill += n
                i += n
                if (fill == buf.size) {
                    val c = buf.copyOf()
                    if (!chunks.offer(c)) { chunks.poll(); chunks.offer(c) }
                    fill = 0
                }
            }
        }
    }

    fun close() {
        running = false
        worker?.interrupt()
        worker = null
        chunks.clear()
    }

    // ------------------------------------------------------------------ pętla

    private fun loop() {
        var fails = 0
        while (running) {
            val chunk = try { chunks.poll(1, TimeUnit.SECONDS) } catch (e: InterruptedException) { break } ?: continue
            if (isSilent(chunk)) continue
            val wait = try {
                translate(chunk)
                fails = 0
                0L
            } catch (e: InterruptedException) {
                break
            } catch (e: QuotaException) {
                onStatus("Limit Gemini wyczerpany — napisy wstrzymane na chwilę")
                chunks.clear()
                20_000L
            } catch (e: KeyException) {
                onStatus("Gemini odrzucił klucz API — sprawdź klucz w ustawieniach")
                60_000L
            } catch (e: Exception) {
                fails++
                Log.w(GeminiLive.TAG, "Napisy oszczędne: błąd ${e.message}")
                if (fails == 3) onStatus("Napisy oszczędne: ${e.message ?: "brak połączenia z Gemini"}".take(140))
                if (fails >= 3) minOf(30_000L, 2_000L * fails) else 0L
            }
            if (wait > 0) try { Thread.sleep(wait) } catch (e: InterruptedException) { break }
        }
        Log.i(GeminiLive.TAG, "Napisy oszczędne: koniec")
    }

    private fun isSilent(c: ShortArray): Boolean {
        var acc = 0L
        for (s in c) acc += abs(s.toInt())
        return acc / c.size < SILENCE
    }

    // ------------------------------------------------------------------ zapytanie

    private class QuotaException : Exception("limit")
    private class KeyException : Exception("klucz")

    private fun body(wav: ByteArray): JSONObject {
        val src = LANG_NAMES[srcLang]?.let { "(język: $it)" } ?: "w obcym języku"
        val sys = "Jesteś tłumaczem napisów telewizyjnych na żywo. Dostajesz $CHUNK_SEC-sekundowy " +
            "fragment ścieżki dźwiękowej programu $src. Zwróć JSON {\"oryginal\": \"…\", \"pl\": \"…\"}: " +
            "oryginal — dosłowny zapis wypowiedzi, pl — naturalne, zwięzłe polskie tłumaczenie do napisów. " +
            "Fragment może zaczynać się i kończyć w połowie zdania: tłumacz tylko to, co słychać, " +
            "niczego nie dopowiadaj. Jeśli nie ma mowy (cisza, muzyka, szum), zwróć puste pola. " +
            "Nie powtarzaj kwestii z poprzednich napisów."
        val parts = JSONArray()
        synchronized(history) {
            if (history.isNotEmpty())
                parts.put(JSONObject().put("text", "Poprzednie napisy: " + history.joinToString(" | ")))
        }
        parts.put(JSONObject().put("inlineData", JSONObject()
            .put("mimeType", "audio/wav")
            .put("data", Base64.encodeToString(wav, Base64.NO_WRAP))))
        val gen = JSONObject()
            .put("temperature", 0.2)
            .put("maxOutputTokens", 300)
            .put("responseMimeType", "application/json")
        if (thinkingField) gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
        return JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", gen)
    }

    private fun translate(chunk: ShortArray) {
        val wav = pcmToWav(chunk)
        repeat(MODELS.size + 2) {
            val model = MODELS[modelIdx]
            val req = Request.Builder()
                .url(URL.format(model))
                .header("x-goog-api-key", apiKey)
                .post(body(wav).toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                when {
                    resp.isSuccessful -> { show(parse(txt)); return }
                    resp.code == 429 -> throw QuotaException()
                    resp.code == 401 || resp.code == 403 -> throw KeyException()
                    resp.code == 400 && txt.contains("API key", true) -> throw KeyException()
                    resp.code == 400 && thinkingField && txt.contains("think", true) -> {
                        Log.i(GeminiLive.TAG, "Napisy oszczędne: model bez thinkingConfig — ponawiam bez")
                        thinkingField = false
                    }
                    (resp.code == 404 || (resp.code == 400 && txt.contains("model", true)))
                        && modelIdx < MODELS.size - 1 -> {
                        modelIdx++
                        Log.i(GeminiLive.TAG, "Napisy oszczędne: model $model niedostępny → ${MODELS[modelIdx]}")
                    }
                    else -> throw Exception("HTTP ${resp.code}: ${txt.take(160)}")
                }
            }
        }
        throw Exception("Gemini nie przyjął zapytania")
    }

    /** Zwraca (oryginał, tłumaczenie) z odpowiedzi generateContent. */
    private fun parse(raw: String): Pair<String, String> {
        val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts") ?: return "" to ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (!p.optBoolean("thought")) sb.append(p.optString("text"))
        }
        val text = sb.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return runCatching {
            val o = JSONObject(text)
            o.optString("oryginal").trim() to o.optString("pl").trim()
        }.getOrElse { "" to text }
    }

    private fun show(r: Pair<String, String>) {
        val pl = r.second.trim().trim('"', '„', '”')
        if (pl.length < 2 || pl.lowercase() in HALLUCINATIONS || pl == "-" || !running) return
        synchronized(history) {
            history.addLast(pl)
            while (history.size > 2) history.removeFirst()
        }
        onSubtitle(r.first, pl)
    }

    private fun pcmToWav(s: ShortArray): ByteArray {
        val dataSize = s.size * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        fun le16(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
        fun le32(v: Int) { le16(v and 0xFFFF); le16((v ushr 16) and 0xFFFF) }
        out.write("RIFF".toByteArray()); le32(36 + dataSize)
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16)
        le16(1); le16(1); le32(RATE); le32(RATE * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(dataSize)
        for (v in s) le16(v.toInt())
        return out.toByteArray()
    }
}
