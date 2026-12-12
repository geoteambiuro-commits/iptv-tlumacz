package pl.iptvtlumacz

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Źródło listy kanałów: konto Xtream Codes, link M3U, plik M3U albo portal MAC (Stalker).
 * Aplikacja trzyma dowolną liczbę źródeł; jedno jest aktywne.
 */
data class Source(
    val id: String = newId(),
    val name: String = "",
    val type: String = TYPE_M3U,
    val url: String = "",        // link M3U, adres serwera Xtream albo adres portalu MAC
    val user: String = "",       // Xtream: login; portal MAC: adres MAC
    val pass: String = "",       // Xtream
    val epgUrl: String = "",     // opcjonalnie: własny adres programu TV
    val userAgent: String = "",  // opcjonalnie: wymagany przez niektórych dostawców
    val format: String = "auto", // Xtream: auto / ts / m3u8
    val count: Int = 0,
    val updated: Long = 0,
    val info: String = "",       // np. „ważne do 12.03.2027 • urządzeń: 2”
) {
    val typeLabel: String
        get() = when (type) {
            TYPE_XTREAM -> "Xtream"
            TYPE_FILE -> "Plik"
            TYPE_STALKER -> "MAC"
            else -> "M3U"
        }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type).put("url", url)
        .put("user", user).put("pass", pass).put("epg", epgUrl).put("ua", userAgent)
        .put("format", format).put("count", count).put("updated", updated).put("info", info)

    companion object {
        const val TYPE_XTREAM = "xtream"
        const val TYPE_M3U = "m3u"
        const val TYPE_FILE = "file"
        const val TYPE_STALKER = "stalker"

        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(10)

        fun fromJson(o: JSONObject) = Source(
            id = o.str("id").ifBlank { newId() },
            name = o.str("name"),
            type = o.str("type").ifBlank { TYPE_M3U },
            url = o.str("url"),
            user = o.str("user"),
            pass = o.str("pass"),
            epgUrl = o.str("epg"),
            userAgent = o.str("ua"),
            format = o.str("format").ifBlank { "auto" },
            count = o.optInt("count", 0),
            updated = o.optLong("updated", 0),
            info = o.str("info"),
        )

        fun listToJson(list: List<Source>): String =
            JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()

        fun listFromJson(s: String): List<Source> = runCatching {
            val a = JSONArray(s)
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { fromJson(it) } }
        }.getOrDefault(emptyList())
    }
}

/** Pole tekstowe z JSON bez pułapki „null” zwracanego przez org.json. */
fun JSONObject.str(key: String): String =
    optString(key).let { if (it == "null") "" else it.trim() }

/** Polska odmiana: 1 kanał, 2 kanały, 5 kanałów. */
fun kanalow(n: Int): String = when {
    n == 1 -> "1 kanał"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "$n kanały"
    else -> "$n kanałów"
}

/** Zrozumiały komunikat zamiast surowego wyjątku. */
fun friendlyError(e: Throwable?): String = when (e) {
    null -> "Nieznany błąd"
    is java.net.UnknownHostException -> "Nie znaleziono serwera — sprawdź adres"
    is java.net.SocketTimeoutException -> "Serwer nie odpowiada (przekroczony czas)"
    is java.net.ConnectException -> "Nie można połączyć się z serwerem — sprawdź adres i port"
    is javax.net.ssl.SSLException ->
        "Błąd połączenia szyfrowanego — spróbuj adresu z http:// zamiast https://"
    is org.json.JSONException -> "Serwer nie odpowiada jak Xtream Codes — sprawdź adres i port"
    is OutOfMemoryError -> "Lista jest za duża dla tego urządzenia"
    else -> e.message ?: e.javaClass.simpleName
}

data class LoadResult(val data: PlaylistData, val info: String = "")

/** Wczytywanie kanałów z dowolnego typu źródła. Wywoływać poza wątkiem UI. */
object SourceLoader {

    fun load(ctx: Context, s: Source): LoadResult = when (s.type) {
        Source.TYPE_XTREAM -> Xtream.load(s)
        Source.TYPE_STALKER -> Stalker.load(s)
        Source.TYPE_FILE -> {
            val f = SourceStore.fileFor(ctx, s.id)
            if (!f.exists())
                throw Exception("Brak zapisanego pliku listy — wybierz plik ponownie (Edytuj)")
            val data = M3U.parse(f.readText())
            if (data.channels.isEmpty()) throw Exception("W pliku nie ma kanałów")
            withEpg(data, s)
        }
        else -> {
            val text = CloudApi.fetchText(s.url, s.userAgent).getOrThrow()
            val data = M3U.parse(text)
            if (data.channels.isEmpty()) throw Exception(
                if (text.trimStart().startsWith("<"))
                    "Pod tym adresem jest strona WWW, a nie lista M3U"
                else "Lista nie zawiera kanałów"
            )
            withEpg(data, s)
        }
    }

    private fun withEpg(d: PlaylistData, s: Source) =
        LoadResult(if (s.epgUrl.isNotBlank()) d.copy(epgUrl = s.epgUrl) else d)
}

/** Obsługa kont Xtream Codes (player_api.php). */
object Xtream {

    data class Link(val server: String, val user: String, val pass: String)

    /** „adres:port”, „http://adres:port/”, „…/player_api.php” → „http://adres:port”. */
    fun normalizeServer(raw: String): String {
        var s = raw.trim().trimEnd('/')
        if (!s.contains("://")) s = "http://$s"
        val u = s.toHttpUrlOrNull() ?: return s
        val defPort = if (u.scheme == "https") 443 else 80
        val port = if (u.port != defPort) ":${u.port}" else ""
        val segs = u.pathSegments.filter { it.isNotBlank() && !it.endsWith(".php", true) }
        val path = if (segs.isEmpty()) "" else "/" + segs.joinToString("/")
        return "${u.scheme}://${u.host}$port$path"
    }

    /** Rozpoznaje link typu http://serwer:port/get.php?username=…&password=… */
    fun fromLink(link: String): Link? {
        val s = link.trim()
        if (s.isBlank()) return null
        val u = (if (s.contains("://")) s else "http://$s").toHttpUrlOrNull() ?: return null
        val user = u.queryParameter("username")?.takeIf { it.isNotBlank() } ?: return null
        val pass = u.queryParameter("password")?.takeIf { it.isNotBlank() } ?: return null
        val last = u.pathSegments.lastOrNull()?.lowercase() ?: return null
        if (last != "get.php" && last != "player_api.php") return null
        return Link(normalizeServer(s), user, pass)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun load(s: Source): LoadResult {
        val api = "${s.url}/player_api.php?username=${enc(s.user)}&password=${enc(s.pass)}"
        val notXtream = "Serwer nie odpowiada jak Xtream Codes — sprawdź adres i port"

        val acc = runCatching { JSONObject(CloudApi.fetchText(api, s.userAgent).getOrThrow()) }
            .getOrElse { e -> throw if (e is org.json.JSONException) Exception(notXtream) else e }
        val ui = acc.optJSONObject("user_info") ?: throw Exception(notXtream)
        if (ui.optInt("auth", 0) != 1) throw Exception("Błędny login lub hasło")
        val status = ui.str("status")
        if (status.isNotBlank() && !status.equals("Active", true))
            throw Exception("Konto u dostawcy: $status")

        val info = mutableListOf<String>()
        ui.str("exp_date").toLongOrNull()?.takeIf { it > 0 }?.let {
            info += "ważne do " + SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
                .format(Date(it * 1000))
        }
        ui.str("max_connections").takeIf { it.isNotBlank() && it != "0" }
            ?.let { info += "urządzeń: $it" }

        val formats = ui.optJSONArray("allowed_output_formats")
            ?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val ext = when (s.format) {
            "ts" -> "ts"
            "m3u8" -> "m3u8"
            else -> if (formats.isEmpty() || "ts" in formats) "ts" else "m3u8"
        }

        // Kategorie: id → nazwa (brak kategorii nie blokuje wczytania)
        val cats = HashMap<String, String>()
        runCatching {
            val a = JSONArray(CloudApi.fetchText("$api&action=get_live_categories", s.userAgent)
                .getOrThrow())
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                cats[c.str("category_id")] = c.str("category_name")
            }
        }

        val streamsText = CloudApi.fetchText("$api&action=get_live_streams", s.userAgent)
            .getOrThrow()
        val arr = runCatching { JSONArray(streamsText) }.getOrNull()
            ?: throw Exception("Serwer nie zwrócił listy kanałów")

        val base = "${s.url}/live/${s.user}/${s.pass}"
        val out = ArrayList<Channel>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sid = o.str("stream_id")
            if (sid.isBlank()) continue
            val name = o.str("name")
            val group = cats[o.str("category_id")] ?: ""
            out += Channel(
                name = name,
                url = "$base/$sid.$ext",
                group = group,
                logo = o.str("stream_icon"),
                lang = M3U.guessLang(name, group),
                tvgId = o.str("epg_channel_id"),
            )
        }
        val epg = s.epgUrl.ifBlank {
            "${s.url}/xmltv.php?username=${enc(s.user)}&password=${enc(s.pass)}"
        }
        return LoadResult(PlaylistData(out, epg), info.joinToString(" • "))
    }
}

/** Pliki list zapisane w aplikacji (import z urządzenia). */
object SourceStore {

    fun fileFor(ctx: Context, id: String) = File(ctx.filesDir, "src_$id.m3u")
    private fun tempFor(ctx: Context, id: String) = File(ctx.filesDir, "import_$id.m3u")

    /** Wczytuje wybrany plik do kopii tymczasowej. Zwraca (liczba kanałów, nazwa pliku). */
    fun importToTemp(ctx: Context, uri: Uri, id: String): Pair<Int, String> {
        val name = displayName(ctx, uri) ?: "lista.m3u"
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw Exception("Nie można otworzyć pliku")
        if (bytes.size > 60 * 1024 * 1024) throw Exception("Plik jest za duży (ponad 60 MB)")
        val text = String(bytes, Charsets.UTF_8).removePrefix("﻿")
        val n = M3U.parse(text).channels.size
        if (n == 0) throw Exception("W pliku nie ma kanałów — czy to na pewno lista M3U?")
        tempFor(ctx, id).writeText(text)
        return n to name
    }

    /** Zatwierdza wybrany plik jako plik listy. */
    fun commitImport(ctx: Context, id: String) {
        val t = tempFor(ctx, id)
        if (!t.exists()) throw Exception("Wybierz plik ponownie")
        val f = fileFor(ctx, id)
        f.delete()
        if (!t.renameTo(f)) { t.copyTo(f, overwrite = true); t.delete() }
    }

    fun deleteFiles(ctx: Context, id: String) {
        fileFor(ctx, id).delete()
        tempFor(ctx, id).delete()
        SourceCache.file(ctx, id).delete()
    }

    fun defaultName(s: Source): String = when (s.type) {
        Source.TYPE_XTREAM -> s.url.toHttpUrlOrNull()?.host ?: "Xtream Codes"
        Source.TYPE_STALKER -> Stalker.normalizePortal(s.url).toHttpUrlOrNull()?.host ?: "Portal MAC"
        Source.TYPE_FILE -> "Plik M3U"
        else -> s.url.toHttpUrlOrNull()?.host ?: "Lista M3U"
    }

    private fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()
}

/** Kopia ostatnio wczytanej listy — aplikacja startuje od razu, odświeża w tle. */
object SourceCache {

    fun file(ctx: Context, id: String) = File(ctx.filesDir, "cache_$id.json")

    fun save(ctx: Context, id: String, d: PlaylistData) {
        runCatching {
            val arr = JSONArray()
            for (c in d.channels) arr.put(
                JSONArray().put(c.name).put(c.url).put(c.group).put(c.logo)
                    .put(c.lang).put(c.tvgId)
            )
            file(ctx, id).writeText(JSONObject().put("epg", d.epgUrl).put("ch", arr).toString())
        }
    }

    fun load(ctx: Context, id: String): PlaylistData? = runCatching {
        val f = file(ctx, id)
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        val a = o.getJSONArray("ch")
        val list = ArrayList<Channel>(a.length())
        for (i in 0 until a.length()) {
            val c = a.getJSONArray(i)
            list += Channel(
                name = c.optString(0), url = c.optString(1), group = c.optString(2),
                logo = c.optString(3), lang = c.optString(4, "auto"), tvgId = c.optString(5),
            )
        }
        PlaylistData(list, o.optString("epg"))
    }.getOrNull()
}
