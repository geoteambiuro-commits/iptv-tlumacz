package pl.iptvtlumacz

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Pobieranie list kanałów i odpowiedzi serwerów Xtream. */
object CloudApi {

    private const val DEFAULT_UA = "Mozilla/5.0 (IPTV-Tlumacz-Android)"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)      // duże listy Xtream potrafią długo spływać
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun fetchText(url: String, userAgent: String = ""): Result<String> = runCatching {
        val req = Request.Builder().url(url.trim())
            .header("User-Agent", userAgent.ifBlank { DEFAULT_UA })
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception(
                when (resp.code) {
                    401, 403 -> "Brak dostępu (HTTP ${resp.code}) — sprawdź link, login lub hasło"
                    404 -> "Nie znaleziono listy pod tym adresem (HTTP 404)"
                    in 500..599 -> "Błąd serwera dostawcy (HTTP ${resp.code}) — spróbuj później"
                    else -> "Serwer odpowiedział błędem HTTP ${resp.code}"
                }
            )
            resp.body?.string() ?: ""
        }
    }
}
