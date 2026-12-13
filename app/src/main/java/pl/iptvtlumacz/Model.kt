package pl.iptvtlumacz

import android.content.Context

data class Channel(
    val name: String,
    val url: String,
    val group: String,
    val logo: String,
    val lang: String,   // "auto" lub kod ISO: de/it/en/fr/es...
    val tvgId: String = "",
)

data class PlaylistData(val channels: List<Channel>, val epgUrl: String)

object M3U {

    private val EXTINF = Regex("""#EXTINF:(-?\d+(?:\.\d+)?)\s*(.*?),(.*)$""")
    private val ATTR = Regex("""([\w-]+)="([^"]*)"""")

    private val LANG_HINTS = mapOf(
        "de" to listOf("germany", "deutsch", "german", "|de|", " de:", "ard", "zdf", "rtl", "prosieben", "sat.1"),
        "it" to listOf("italy", "italia", "italian", "|it|", " it:", "rai", "mediaset", "canale 5"),
        "en" to listOf("uk", "usa", "united kingdom", "english", "|en|", "bbc", "itv", "sky news", "cnn"),
        "fr" to listOf("france", "french", "|fr|", " fr:", "tf1", "canal+", "m6"),
        "es" to listOf("spain", "españa", "spanish", "|es|", " es:", "antena 3", "telecinco", "la sexta", "tve"),
    )

    fun guessLang(name: String, group: String): String {
        val hay = "$name $group".lowercase()
        for ((lang, hints) in LANG_HINTS)
            if (hints.any { hay.contains(it) }) return lang
        return "auto"
    }

    fun parse(text: String): PlaylistData {
        val out = mutableListOf<Channel>()
        var epgUrl = ""
        var name: String? = null
        var attrs: Map<String, String> = emptyMap()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXTM3U") -> {
                    val a = ATTR.findAll(line).associate { it.groupValues[1] to it.groupValues[2] }
                    epgUrl = a["url-tvg"] ?: a["x-tvg-url"] ?: ""
                }
                line.startsWith("#EXTINF") -> {
                    EXTINF.find(line)?.let { m ->
                        attrs = ATTR.findAll(m.groupValues[2])
                            .associate { it.groupValues[1] to it.groupValues[2] }
                        name = m.groupValues[3].trim()
                    }
                }
                line.startsWith("#") -> {}
                name != null -> {
                    val group = attrs["group-title"] ?: ""
                    out += Channel(
                        name = name!!,
                        url = line,
                        group = group,
                        logo = attrs["tvg-logo"] ?: "",
                        lang = guessLang(name!!, group),
                        tvgId = attrs["tvg-id"] ?: "",
                    )
                    name = null; attrs = emptyMap()
                }
            }
        }
        return PlaylistData(out, epgUrl)
    }
}

/** Nazwy języków do promptu tłumaczenia. */
val LANG_NAMES = mapOf(
    "de" to "niemiecki", "it" to "włoski", "en" to "angielski",
    "fr" to "francuski", "es" to "hiszpański", "pt" to "portugalski",
    "nl" to "niderlandzki", "tr" to "turecki", "ru" to "rosyjski",
    "uk" to "ukraiński", "cs" to "czeski", "sk" to "słowacki",
)

/** Typowe „napisy-widma” modeli mowy przy ciszy lub muzyce — odfiltrowujemy. */
val HALLUCINATIONS = setOf(
    "thank you.", "thanks for watching.", "thank you for watching.",
    "dziękuję.", "dziękuję za oglądanie.", "...",
    "untertitel im auftrag des zdf für funk, 2017",
    "sottotitoli creati dalla comunità amara.org",
    "sous-titres réalisés para la communauté d'amara.org",
    "subtítulos realizados por la comunidad de amara.org",
)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("iptv", Context.MODE_PRIVATE)

    /** Wszystkie listy kanałów (Xtream, linki M3U, pliki). */
    var sources: List<Source>
        get() = Source.listFromJson(sp.getString("sources", "[]") ?: "[]")
        set(v) = sp.edit().putString("sources", Source.listToJson(v)).apply()

    /** Id aktywnej listy ("" gdy brak). */
    var activeSourceId: String
        get() = sp.getString("activeSource", "") ?: ""
        set(v) = sp.edit().putString("activeSource", v).apply()

    /** Klucz Google Gemini — tłumaczenie na żywo. */
    var geminiKey: String
        get() = sp.getString("gemini", "") ?: ""
        set(v) = sp.edit().putString("gemini", v).apply()

    /** Lektor na żywo zamiast samych napisów. */
    var geminiVoice: Boolean
        get() = sp.getBoolean("geminiVoice", false)
        set(v) = sp.edit().putBoolean("geminiVoice", v).apply()

    /** Tryb tłumaczenia: live = napisy na żywo, cheap = napisy oszczędne, voice = lektor. */
    var trMode: String
        get() = sp.getString("trMode", null) ?: if (geminiVoice) "voice" else "live"
        set(v) = sp.edit().putString("trMode", v).putBoolean("geminiVoice", v == "voice").apply()

    var lang: String
        get() = sp.getString("lang", "auto") ?: "auto"
        set(v) = sp.edit().putString("lang", v).apply()

    var showOrig: Boolean
        get() = sp.getBoolean("showOrig", true)
        set(v) = sp.edit().putBoolean("showOrig", v).apply()

    var favorites: Set<String>
        get() = sp.getStringSet("favs", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("favs", HashSet(v)).apply()

    /** Rozmiar polskiej linii napisów w sp (16–32). */
    var subSize: Int
        get() = sp.getInt("subSize", 21)
        set(v) = sp.edit().putInt("subSize", v).apply()

    /** Pozycja napisów: 3 przy krawędzi, 0 nisko, 1 średnio, 2 wysoko. */
    var subPos: Int
        get() = sp.getInt("subPos", 0)
        set(v) = sp.edit().putInt("subPos", v).apply()

    /** Ciemne tło pod napisami. */
    var subBg: Boolean
        get() = sp.getBoolean("subBg", true)
        set(v) = sp.edit().putBoolean("subBg", v).apply()

    /** Kolor polskiej linii napisów (ARGB). */
    var subColor: Int
        get() = sp.getInt("subColor", 0xFFFFE14D.toInt())
        set(v) = sp.edit().putInt("subColor", v).apply()

    /** Ostatnio oglądany kanał (adres|nazwa). */
    var lastChannel: String
        get() = sp.getString("lastCh", "") ?: ""
        set(v) = sp.edit().putString("lastCh", v).apply()

    /** Zapis ostatniej awarii (czarna skrzynka). */
    var lastCrash: String
        get() = sp.getString("lastCrash", "") ?: ""
        set(v) = sp.edit().putString("lastCrash", v).commit().let { }

    /**
     * Jednorazowe porządki po starszych wersjach:
     * pojedyncza playlista → pierwsza lista na nowej liście źródeł,
     * klucze Groq/OpenAI/Claude i tryb porcji → usunięte.
     */
    fun migrate() {
        val old = sp.getString("m3u", "") ?: ""
        if (old.isNotBlank() && sources.isEmpty()) {
            val x = Xtream.fromLink(old)
            val draft = if (x != null)
                Source(type = Source.TYPE_XTREAM, url = x.server, user = x.user, pass = x.pass)
            else Source(type = Source.TYPE_M3U, url = old.trim())
            val src = draft.copy(name = SourceStore.defaultName(draft))
            sources = listOf(src)
            activeSourceId = src.id
        }
        sp.edit().remove("m3u").remove("openai").remove("anthropic").remove("fastMode").apply()
    }
}
