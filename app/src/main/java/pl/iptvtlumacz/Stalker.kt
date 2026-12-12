package pl.iptvtlumacz

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Błąd zgłoszony przez portal (nie próbujemy wtedy kolejnych adresów). */
class PortalException(msg: String) : Exception(msg)

/**
 * Portal MAC (Stalker / Ministra) — aplikacja przedstawia się jako dekoder MAG250.
 *
 * 1. handshake → token sesji, 2. get_profile (rejestracja dekodera),
 * 3. get_genres + get_all_channels → lista kanałów,
 * 4. przy włączaniu kanału create_link → jednorazowy adres strumienia (wygasa, więc
 *    w kanale zapisujemy tylko polecenie portalu: „stalker:<cmd>”).
 */
object Stalker {

    const val PREFIX = "stalker:"
    const val UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 " +
        "(KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

    private class Session(val api: String, val root: String, val referer: String, val token: String)

    private val sessions = ConcurrentHashMap<String, Session>()

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** „001a79123456”, „00-1A-79-12-34-56” → „00:1A:79:12:34:56”; null gdy to nie MAC. */
    fun normalizeMac(raw: String): String? {
        val cleaned = raw.trim().uppercase().filter { it != ':' && it != '-' && it != ' ' && it != '.' }
        if (cleaned.length != 12 || !cleaned.all { it in "0123456789ABCDEF" }) return null
        return cleaned.chunked(2).joinToString(":")
    }

    fun normalizePortal(raw: String): String {
        val s = raw.trim()
        return if (s.contains("://")) s else "http://$s"
    }

    /** Zapomina sesję (po edycji lub usunięciu listy). */
    fun forget(sourceId: String) {
        sessions.remove(sourceId)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun hex(algo: String, s: String): String =
        MessageDigest.getInstance(algo).digest(s.toByteArray())
            .joinToString("") { "%02X".format(it) }

    /** Możliwe adresy API portalu — różne instalacje mają je w różnych miejscach. */
    private fun endpoints(portal: String): Triple<String, String, List<String>> {
        val u = portal.toHttpUrlOrNull() ?: throw PortalException("Nieprawidłowy adres portalu")
        val defPort = if (u.scheme == "https") 443 else 80
        val root = "${u.scheme}://${u.host}" + (if (u.port != defPort) ":${u.port}" else "")
        val path = u.encodedPath
        val prefix = path.substringBefore("/c/", "").trimEnd('/')
        val list = mutableListOf<String>()
        if (path.endsWith(".php")) list += root + path
        if (prefix.isNotBlank()) {
            list += "$root$prefix/server/load.php"
            list += "$root$prefix/portal.php"
        }
        list += "$root/portal.php"
        list += "$root/stalker_portal/server/load.php"
        list += "$root/server/load.php"
        val referer = "$root$prefix/c/"
        return Triple(root, referer, list.distinct())
    }

    private fun call(api: String, query: String, mac: String, referer: String, token: String?): JSONObject {
        val b = Request.Builder()
            .url("$api?$query&JsHttpRequest=1-xml")
            .header("User-Agent", UA)
            .header("X-User-Agent", "Model: MAG250; Link: WiFi")
            .header("Referer", referer)
            .header("Accept", "*/*")
            .header("Cookie", "mac=$mac; stb_lang=en; timezone=Europe%2FWarsaw;")
        if (!token.isNullOrBlank()) b.header("Authorization", "Bearer $token")
        http.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception("HTTP ${r.code}")
            val body = r.body?.string().orEmpty()
            val start = body.indexOf('{')
            if (start < 0) throw Exception("Odpowiedź portalu nie jest JSON")
            return JSONObject(body.substring(start))
        }
    }

    private fun connect(src: Source): Session {
        val mac = normalizeMac(src.user) ?: throw PortalException("Nieprawidłowy adres MAC")
        val (root, referer, apis) = endpoints(normalizePortal(src.url))
        var lastErr: Throwable? = null
        for (api in apis) {
            try {
                val js = call(api, "type=stb&action=handshake&token=&prehash=0", mac, referer, null)
                    .optJSONObject("js") ?: continue
                val token = js.str("token")
                if (token.isBlank()) continue
                val s = Session(api, root, referer, token)
                profile(s, mac)
                sessions[src.id] = s
                return s
            } catch (e: PortalException) {
                throw e
            } catch (e: Exception) {
                lastErr = e
            }
        }
        val e = lastErr
        if (e is java.net.UnknownHostException || e is java.net.ConnectException ||
            e is java.net.SocketTimeoutException) throw e
        throw PortalException(
            "Portal nie odpowiada jak Stalker/MAG — sprawdź adres (zwykle kończy się na /c/)"
        )
    }

    /** Rejestracja „dekodera” — część portali bez tego nie wydaje kanałów. */
    private fun profile(s: Session, mac: String) {
        val sn = hex("MD5", mac).take(13)
        val q = "type=stb&action=get_profile&hd=1&num_banks=2&stb_type=MAG250&client_type=STB" +
            "&image_version=218&video_out=hdmi&auth_second_step=1&hw_version=1.7-BD-00" +
            "&not_valid_token=0&api_signature=262&prehash=" +
            "&sn=$sn&device_id=${hex("SHA-256", mac)}&device_id2=${hex("SHA-256", sn)}" +
            "&signature=${hex("SHA-256", sn + mac)}" +
            "&timestamp=${System.currentTimeMillis() / 1000}"
        val js = runCatching { call(s.api, q, mac, s.referer, s.token).optJSONObject("js") }
            .getOrNull() ?: return
        val block = js.str("block_msg")
        if (block.isNotBlank()) throw PortalException("Portal: $block")
    }

    private fun logo(s: Session, l: String): String = when {
        l.isBlank() -> ""
        l.startsWith("http") -> l
        l.startsWith("/") -> s.root + l
        else -> ""
    }

    private fun accountInfo(s: Session, mac: String): String {
        val parts = mutableListOf("MAC $mac")
        runCatching {
            val js = call(s.api, "type=account_info&action=get_main_info", mac, s.referer, s.token)
                .optJSONObject("js")
            if (js != null) {
                val raw = js.str("end_date").ifBlank { js.str("phone") }
                Regex("""\d{4}-\d{2}-\d{2}|\d{1,2}[./]\d{1,2}[./]\d{4}""").find(raw)
                    ?.let { parts += "ważne do ${it.value}" }
            }
        }
        return parts.joinToString(" • ")
    }

    fun load(src: Source): LoadResult {
        val mac = normalizeMac(src.user) ?: throw PortalException("Nieprawidłowy adres MAC")
        val s = connect(src)

        val genres = HashMap<String, String>()
        runCatching {
            val a = call(s.api, "type=itv&action=get_genres", mac, s.referer, s.token).optJSONArray("js")
            if (a != null) for (i in 0 until a.length()) {
                val g = a.optJSONObject(i) ?: continue
                genres[g.str("id")] = g.str("title")
            }
        }

        val items = ArrayList<JSONObject>()
        runCatching {
            val a = call(s.api, "type=itv&action=get_all_channels", mac, s.referer, s.token)
                .optJSONObject("js")?.optJSONArray("data")
            if (a != null) for (i in 0 until a.length()) a.optJSONObject(i)?.let { items += it }
        }
        // Część portali nie ma get_all_channels — wtedy pobieramy listę stronami
        if (items.isEmpty()) {
            var page = 1
            while (page <= 300) {
                val js = runCatching {
                    call(
                        s.api,
                        "type=itv&action=get_ordered_list&genre=*&fav=0&sortby=number&hd=0&p=$page",
                        mac, s.referer, s.token,
                    ).optJSONObject("js")
                }.getOrNull() ?: break
                val data = js.optJSONArray("data") ?: break
                if (data.length() == 0) break
                for (i in 0 until data.length()) data.optJSONObject(i)?.let { items += it }
                val total = js.optInt("total_items", 0)
                if (total in 1..items.size) break
                page++
            }
        }
        if (items.isEmpty()) throw PortalException(
            "Portal nie zwrócił kanałów — sprawdź, czy dostawca aktywował ten adres MAC"
        )

        val out = ArrayList<Channel>(items.size)
        for (o in items) {
            var cmd = o.str("cmd")
            if (cmd.isBlank()) cmd = o.optJSONArray("cmds")?.optJSONObject(0)?.str("url").orEmpty()
            if (cmd.isBlank()) continue
            val name = o.str("name")
            val group = genres[o.str("tv_genre_id")] ?: ""
            out += Channel(
                name = name,
                url = PREFIX + cmd,
                group = group,
                logo = logo(s, o.str("logo")),
                lang = M3U.guessLang(name, group),
                tvgId = o.str("xmltv_id"),
            )
        }
        return LoadResult(PlaylistData(out, src.epgUrl), accountInfo(s, mac))
    }

    private fun stripCmd(c: String): String {
        val t = c.trim()
        return if (t.contains(' ')) t.substringAfterLast(' ') else t
    }

    private fun playable(u: String) =
        u.startsWith("http") || u.startsWith("rtmp") || u.startsWith("udp") || u.startsWith("rtsp")

    /** Jednorazowy adres strumienia dla kanału. Wywoływać poza wątkiem UI. */
    fun resolve(src: Source, cmd: String): String {
        val mac = normalizeMac(src.user) ?: throw PortalException("Nieprawidłowy adres MAC")
        repeat(2) {
            val s = sessions[src.id] ?: connect(src)
            val link = runCatching {
                call(
                    s.api,
                    "type=itv&action=create_link&cmd=${enc(cmd)}&series=&forced_storage=undefined" +
                        "&disable_ad=0&download=0",
                    mac, s.referer, s.token,
                ).optJSONObject("js")?.str("cmd")
            }.getOrNull()
            val url = link?.let { stripCmd(it) }.orEmpty()
            if (playable(url)) return url
            sessions.remove(src.id)   // sesja mogła wygasnąć — kolejna próba z nowym tokenem
        }
        val direct = stripCmd(cmd)
        if (playable(direct) && !direct.contains("localhost")) return direct
        throw PortalException("Portal nie wydał adresu strumienia dla tego kanału")
    }
}
