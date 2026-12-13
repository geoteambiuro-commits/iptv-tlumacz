package pl.iptvtlumacz

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/** Ekrany aplikacji (poza odtwarzaczem). */
sealed class Screen {
    object Main : Screen()
    object Playlists : Screen()
    data class Edit(val source: Source?, val type: String) : Screen()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Czarna skrzynka: zapisz błąd, żeby pokazać go po ponownym uruchomieniu.
        val prefsForCrash = Prefs(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { prefsForCrash.lastCrash = e.stackTraceToString().take(4000) }
            previous?.uncaughtException(thread, e)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val crash = prefsForCrash.lastCrash
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = Bg, surface = Panel, primary = Accent,
                onBackground = TextC, onSurface = TextC,
            )) {
                if (crash.isNotBlank()) {
                    CrashScreen(crash) {
                        prefsForCrash.lastCrash = ""
                        recreate()
                    }
                } else {
                    App()
                }
            }
        }
    }
}

@Composable
fun CrashScreen(text: String, onClose: () -> Unit) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(16.dp),
    ) {
        Text("Poprzednie uruchomienie zakończyło się błędem",
            color = TextC, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text("Skopiuj poniższą treść i wyślij ją Claude do naprawy:",
            color = Dim, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        Text(
            text, color = Color(0xFFE8B9B9), fontSize = 11.sp,
            modifier = Modifier.weight(1f)
                .background(Panel, RoundedCornerShape(8.dp))
                .padding(10.dp)
                .verticalScroll(rememberScrollState()),
        )
        Spacer(Modifier.height(10.dp))
        Row {
            Button(onClick = {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
            }) { Text("Kopiuj błąd") }
            Spacer(Modifier.width(10.dp))
            OutlinedButton(onClick = onClose) { Text("Uruchom aplikację") }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun App() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(context).also { it.migrate() } }

    // --- listy kanałów
    var sources by remember { mutableStateOf(prefs.sources) }
    var activeId by remember { mutableStateOf(prefs.activeSourceId) }
    var channels by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var loadingId by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var editError by remember { mutableStateOf<String?>(null) }
    var screen by remember { mutableStateOf<Screen>(Screen.Main) }

    // --- interfejs
    var status by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(1) }          // 0 Ulubione, 1 Wszystkie, 2 Kategorie
    var selectedGroup by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(prefs.favorites) }
    var epgTick by remember { mutableIntStateOf(0) }

    // --- odtwarzanie
    var playing by remember { mutableStateOf<Channel?>(null) }
    var playList by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var tuneSeq by remember { mutableIntStateOf(0) }   // unieważnia spóźnione linki z portalu MAC
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var subOrig by remember { mutableStateOf("") }
    var subPl by remember { mutableStateOf("") }
    var subStamp by remember { mutableLongStateOf(0L) }
    var lectorSpeaking by remember { mutableStateOf(false) }
    var lang by remember { mutableStateOf(prefs.lang) }
    var showOrig by remember { mutableStateOf(prefs.showOrig) }

    val activeSource = sources.firstOrNull { it.id == activeId }

    val engine = remember {
        AudioEngine(
            context = context,
            config = { EngineConfig(prefs.lang, prefs.geminiKey, prefs.trMode) },
            onSubtitle = { o, p -> subOrig = o; subPl = p; subStamp = System.currentTimeMillis() },
            onStatus = { status = it },
            onVoiceActive = { speaking -> lectorSpeaking = speaking },
        )
    }

    LaunchedEffect(subStamp) {
        if (subStamp == 0L) return@LaunchedEffect
        delay(9000)
        if (System.currentTimeMillis() - subStamp >= 9000) { subOrig = ""; subPl = "" }
    }

    // Lektor mówi → przycisz oryginalną ścieżkę (jak w telewizyjnym lektorze)
    LaunchedEffect(lectorSpeaking, player) {
        player?.volume = if (lectorSpeaking && prefs.trMode == "voice") 0.22f else 1f
    }

    // Komunikaty znikają same po 6 s
    LaunchedEffect(status) {
        if (status.isBlank()) return@LaunchedEffect
        delay(6000)
        status = ""
    }

    // ------------------------------------------------------------ logika list

    fun saveSources(list: List<Source>) {
        sources = list
        prefs.sources = list
    }

    fun loadEpg(raw: String) {
        val url = raw.split(',').firstOrNull()?.trim().orEmpty()
        if (url.isBlank() || (Epg.currentUrl == url && Epg.loaded())) return
        scope.launch {
            val r = withContext(Dispatchers.IO) { Epg.load(url) }
            if (r.isSuccess) epgTick++
        }
    }

    suspend fun reload(src: Source) {
        loadingId = src.id
        if (activeId == src.id) loadError = null
        val r = withContext(Dispatchers.IO) { runCatching { SourceLoader.load(context, src) } }
        if (loadingId == src.id) loadingId = null
        val res = r.getOrNull()
        if (res != null && res.data.channels.isNotEmpty()) {
            withContext(Dispatchers.IO) { SourceCache.save(context, src.id, res.data) }
            val current = sources.firstOrNull { it.id == src.id } ?: return
            saveSources(sources.map {
                if (it.id == src.id) current.copy(
                    count = res.data.channels.size,
                    updated = System.currentTimeMillis(),
                    info = res.info,
                ) else it
            })
            if (activeId == src.id) {
                channels = res.data.channels
                loadEpg(res.data.epgUrl)
            }
        } else {
            val msg = if (res != null) "Lista nie zawiera kanałów" else friendlyError(r.exceptionOrNull())
            if (activeId == src.id && channels.isEmpty()) loadError = msg
            else status = "„${src.name}”: $msg"
        }
    }

    fun openSource(src: Source, forceRefresh: Boolean = false) {
        if (activeId != src.id) {
            Epg.clear()
            epgTick++
            tab = 1; selectedGroup = null; search = ""
        }
        activeId = src.id
        prefs.activeSourceId = src.id
        loadError = null
        scope.launch {
            val cached = withContext(Dispatchers.IO) { SourceCache.load(context, src.id) }
            if (activeId != src.id) return@launch
            channels = cached?.channels ?: emptyList()
            cached?.let { loadEpg(it.epgUrl) }
            val stale = System.currentTimeMillis() - src.updated > 6 * 3_600_000L
            if (cached == null || forceRefresh || stale) reload(src)
        }
    }

    fun refresh(src: Source) {
        if (src.id == activeId) openSource(src, forceRefresh = true)
        else scope.launch { reload(src) }
    }

    fun delete(src: Source) {
        val rest = sources.filter { it.id != src.id }
        saveSources(rest)
        scope.launch(Dispatchers.IO) { SourceStore.deleteFiles(context, src.id) }
        Stalker.forget(src.id)
        if (activeId == src.id) {
            channels = emptyList()
            Epg.clear(); epgTick++
            val next = rest.firstOrNull()
            if (next != null) openSource(next) else { activeId = ""; prefs.activeSourceId = "" }
        }
        status = "Usunięto listę „${src.name}”"
    }

    fun save(draft: Source, filePicked: Boolean) {
        if (saving) return
        saving = true
        editError = null
        val isNew = sources.none { it.id == draft.id }
        scope.launch {
            var s = draft
            var note = ""
            if (s.type == Source.TYPE_M3U) {
                val x = Xtream.fromLink(s.url)
                if (x != null) {
                    s = s.copy(type = Source.TYPE_XTREAM, url = x.server, user = x.user, pass = x.pass)
                    note = " (rozpoznano Xtream Codes)"
                } else if (!s.url.contains("://")) s = s.copy(url = "http://${s.url}")
            }
            if (s.type == Source.TYPE_XTREAM) s = s.copy(url = Xtream.normalizeServer(s.url))
            if (s.type == Source.TYPE_STALKER) s = s.copy(
                url = Stalker.normalizePortal(s.url),
                user = Stalker.normalizeMac(s.user) ?: s.user,
            )
            Stalker.forget(s.id)
            if (s.name.isBlank()) s = s.copy(name = SourceStore.defaultName(s))

            val checked = s
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (checked.type == Source.TYPE_FILE && filePicked)
                        SourceStore.commitImport(context, checked.id)
                    SourceLoader.load(context, checked)
                }
            }
            saving = false
            val res = r.getOrNull()
            if (res == null) { editError = friendlyError(r.exceptionOrNull()); return@launch }
            if (res.data.channels.isEmpty()) { editError = "Lista nie zawiera żadnych kanałów"; return@launch }

            val final = checked.copy(
                count = res.data.channels.size,
                updated = System.currentTimeMillis(),
                info = res.info,
            )
            saveSources(if (isNew) sources + final else sources.map { if (it.id == final.id) final else it })
            withContext(Dispatchers.IO) { SourceCache.save(context, final.id, res.data) }
            if (activeId != final.id) { Epg.clear(); epgTick++ }
            activeId = final.id
            prefs.activeSourceId = final.id
            channels = res.data.channels
            loadError = null
            tab = 1; selectedGroup = null; search = ""
            loadEpg(res.data.epgUrl)
            screen = Screen.Main
            status = "„${final.name}”: ${kanalow(final.count)}$note"
        }
    }

    /** Listy odebrane z drugiego urządzenia — dodaje tylko te, których jeszcze nie ma. */
    fun mergeReceived(incoming: List<Source>): Int {
        val add = incoming
            .filter { inc ->
                sources.none { it.type == inc.type && it.url == inc.url && it.user == inc.user }
            }
            .map { inc ->
                val id = if (sources.any { it.id == inc.id }) Source.newId() else inc.id
                inc.copy(id = id, count = 0, updated = 0)
            }
        if (add.isEmpty()) return 0
        saveSources(sources + add)
        if (activeSource == null) openSource(add.first())
        return add.size
    }

    // ------------------------------------------------------------ odtwarzanie

    fun toggleFav(ch: Channel) {
        favorites = if (ch.url in favorites) favorites - ch.url else favorites + ch.url
        prefs.favorites = favorites
    }

    fun stopPlayback() {
        tuneSeq += 1
        engine.stop()
        player?.release()
        player = null
        playing = null
        subOrig = ""; subPl = ""; status = ""
    }

    fun startPlayer(ch: Channel, list: List<Channel>, streamUrl: String, userAgent: String) {
        val p = engine.buildPlayer(userAgent)
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                status = "Kanał nie odpowiada (${error.errorCodeName}). Spróbuj innego " +
                    "albo zmień format strumienia w ustawieniach listy."
            }
        })
        p.setMediaItem(MediaItem.fromUri(streamUrl))
        p.prepare()
        p.playWhenReady = true
        player = p
        playing = ch
        playList = list.ifEmpty { channels }
        engine.start()
        prefs.lastChannel = ch.url + "|" + ch.name
    }

    fun tune(ch: Channel, list: List<Channel>) {
        stopPlayback()
        if (ch.lang != "auto") { lang = ch.lang; prefs.lang = ch.lang }
        tuneSeq += 1
        val seq = tuneSeq
        val src = activeSource
        val ua = src?.userAgent.orEmpty()
        if (ch.url.startsWith(Stalker.PREFIX) && src != null) {
            // Portal MAC: adres strumienia jest jednorazowy — pobieramy go przy każdym włączeniu
            status = "Łączę z portalem…"
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching { Stalker.resolve(src, ch.url.removePrefix(Stalker.PREFIX)) }
                }
                if (seq != tuneSeq) return@launch          // w międzyczasie wybrano inny kanał
                val real = r.getOrNull()
                if (real == null) {
                    status = "Nie udało się włączyć kanału: ${friendlyError(r.exceptionOrNull())}"
                    return@launch
                }
                status = ""
                startPlayer(ch, list, real, ua.ifBlank { Stalker.UA })
            }
        } else startPlayer(ch, list, ch.url, ua)
    }

    /** Kanał wcześniej/dalej — w obrębie listy, z której go wybrano (np. kategorii). */
    fun step(delta: Int) {
        val cur = playing ?: return
        val list = playList.ifEmpty { channels }
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.url == cur.url }.coerceAtLeast(0)
        tune(list[((i + delta) % list.size + list.size) % list.size], list)
    }

    var epgLine by remember { mutableStateOf("") }
    LaunchedEffect(playing, epgTick) {
        while (playing != null) {
            val (nowT, nextT) = playing?.let { Epg.nowNext(it) } ?: (null to null)
            epgLine = listOfNotNull(
                nowT?.let { "Teraz: $it" },
                nextT?.let { "Potem: $it" },
            ).joinToString("   •   ")
            delay(60_000)
        }
        epgLine = ""
    }

    LaunchedEffect(Unit) {
        (activeSource ?: sources.firstOrNull())?.let { openSource(it) }
    }
    DisposableEffect(Unit) { onDispose { stopPlayback() } }

    // ------------------------------------------------------------ ekrany

    val current = screen
    when {
        playing != null && player != null -> {
            BackHandler { stopPlayback() }
            PlayerScreen(
                channel = playing!!,
                player = player!!,
                subOrig = if (showOrig) subOrig else "",
                subPl = subPl,
                status = status,
                subSize = prefs.subSize,
                subPos = prefs.subPos,
                subBg = prefs.subBg,
                subColor = prefs.subColor,
                epgLine = epgLine,
                showOrig = showOrig,
                isFav = playing!!.url in favorites,
                onToggleOrig = { showOrig = !showOrig; prefs.showOrig = showOrig },
                onToggleFav = { toggleFav(playing!!) },
                onPrev = { step(-1) },
                onNext = { step(+1) },
                onBack = { stopPlayback() },
            )
        }

        current is Screen.Edit -> SourceEditScreen(
            initial = current.source,
            initialType = current.type,
            saving = saving,
            error = editError,
            onCancel = { if (!saving) { editError = null; screen = Screen.Playlists } },
            onSave = { draft, picked -> save(draft, picked) },
        )

        current is Screen.Playlists -> PlaylistsScreen(
            sources = sources,
            activeId = activeId,
            loadingId = loadingId,
            onBack = { screen = Screen.Main },
            onOpen = { openSource(it); screen = Screen.Main },
            onRefresh = { refresh(it) },
            onEdit = { editError = null; screen = Screen.Edit(it, it.type) },
            onDelete = { delete(it) },
            onAdd = { type -> editError = null; screen = Screen.Edit(null, type) },
        )

        else -> MainScreen(
            sources = sources,
            activeSource = activeSource,
            channels = channels,
            loading = loadingId != null && loadingId == activeId,
            loadError = loadError,
            favorites = favorites,
            lastChannel = prefs.lastChannel,
            epgTick = epgTick,
            tab = tab, onTab = { tab = it; selectedGroup = null },
            selectedGroup = selectedGroup, onGroup = { selectedGroup = it },
            search = search, onSearch = { search = it },
            searchOpen = searchOpen, onSearchOpen = { searchOpen = it; if (!it) search = "" },
            status = status,
            onPick = { ch, list -> tune(ch, list) },
            onToggleFav = { toggleFav(it) },
            onPlaylists = { screen = Screen.Playlists },
            onAdd = { type -> editError = null; screen = Screen.Edit(null, type) },
            onRetry = { activeSource?.let { refresh(it) } },
            onSettings = { showSettings = true },
        )
    }

    if (showSettings) {
        SettingsDialog(
            prefs = prefs,
            sources = sources,
            lang = lang, onLang = { lang = it; prefs.lang = it },
            showOrig = showOrig, onShowOrig = { showOrig = it; prefs.showOrig = it },
            onManageLists = { showSettings = false; screen = Screen.Playlists },
            onSourcesReceived = { mergeReceived(it) },
            onClose = { showSettings = false },
        )
    }
}

@Composable
fun MainScreen(
    sources: List<Source>,
    activeSource: Source?,
    channels: List<Channel>,
    loading: Boolean,
    loadError: String?,
    favorites: Set<String>,
    lastChannel: String,
    epgTick: Int,
    tab: Int, onTab: (Int) -> Unit,
    selectedGroup: String?, onGroup: (String?) -> Unit,
    search: String, onSearch: (String) -> Unit,
    searchOpen: Boolean, onSearchOpen: (Boolean) -> Unit,
    status: String,
    onPick: (Channel, List<Channel>) -> Unit,
    onToggleFav: (Channel) -> Unit,
    onPlaylists: () -> Unit,
    onAdd: (String) -> Unit,
    onRetry: () -> Unit,
    onSettings: () -> Unit,
) {
    // Kolejność kategorii jak u dostawcy (nie alfabetycznie)
    val groups = remember(channels) { channels.groupBy { it.group.ifBlank { "Inne" } } }

    Column(Modifier.fillMaxSize().background(Bg)) {
        // Pasek górny: nazwa aktywnej listy = przełącznik list
        Column(Modifier.background(TopBar).statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .tvFocusBorder(RoundedCornerShape(8.dp))
                        .clickable(onClick = onPlaylists)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(
                            activeSource?.name ?: "IPTV Tłumacz",
                            color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            when {
                                activeSource == null -> "Dodaj listę kanałów"
                                sources.size > 1 -> "${activeSource.typeLabel} • ${kanalow(channels.size)} • " +
                                    "list: ${sources.size}"
                                else -> "${activeSource.typeLabel} • ${kanalow(channels.size)}"
                            },
                            color = OnTopBar, fontSize = 12.sp, maxLines = 1,
                        )
                    }
                    if (sources.isNotEmpty())
                        Icon(Icons.Filled.ArrowDropDown, "Zmień listę", tint = Color.White)
                }
                if (channels.isNotEmpty()) IconButton(onClick = { onSearchOpen(!searchOpen) }) {
                    Icon(Icons.Filled.Search, "Szukaj", tint = Color.White)
                }
                IconButton(onClick = onPlaylists) {
                    Icon(Icons.Filled.Menu, "Listy kanałów", tint = Color.White)
                }
                IconButton(onClick = onSettings) {
                    Icon(Icons.Filled.Settings, "Ustawienia", tint = Color.White)
                }
            }
            if (searchOpen && channels.isNotEmpty()) {
                OutlinedTextField(
                    value = search, onValueChange = onSearch,
                    placeholder = { Text("Szukaj kanału...", color = Dim) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            if (channels.isNotEmpty())
                TabRow(selectedTabIndex = tab, containerColor = TopBar, contentColor = Color.White) {
                    listOf("ULUBIONE", "WSZYSTKIE", "KATEGORIE").forEachIndexed { i, t ->
                        Tab(selected = tab == i, onClick = { onTab(i) },
                            text = { Text(t, fontSize = 13.sp,
                                color = if (tab == i) Color.White else OnTopBar) })
                    }
                }
        }

        if (loading && channels.isNotEmpty())
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Accent)

        if (status.isNotBlank())
            Text(status, color = Dim, fontSize = 12.5.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))

        // Brak list → ekran powitalny
        if (sources.isEmpty()) {
            WelcomeAdd(onAdd = onAdd, onOpenSettings = onSettings)
            return@Column
        }

        // Lista się wczytuje albo nie udało się jej wczytać
        if (channels.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (loadError != null) {
                    Text("Nie udało się wczytać listy", color = TextC, fontSize = 17.sp,
                        fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(loadError, color = Dim, fontSize = 14.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onRetry) { Text("Spróbuj ponownie") }
                    TextButton(onClick = onPlaylists) { Text("Zarządzaj listami", color = Accent) }
                } else {
                    CircularProgressIndicator(color = Accent)
                    Spacer(Modifier.height(14.dp))
                    Text("Wczytuję „${activeSource?.name ?: ""}”…", color = TextC, fontSize = 15.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("Duże listy Xtream mogą wczytywać się do minuty.",
                        color = Dim, fontSize = 13.sp, textAlign = TextAlign.Center)
                }
            }
            return@Column
        }

        // Wznów ostatni kanał
        val lastUrl = lastChannel.substringBefore("|")
        val lastName = lastChannel.substringAfter("|", "")
        val lastCh = channels.firstOrNull { it.url == lastUrl }
        if (lastCh != null && lastName.isNotBlank() && search.isBlank()) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .background(Panel2, RoundedCornerShape(10.dp))
                    .tvFocusBorder()
                    .clickable { onPick(lastCh, channels) }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("▶", color = Accent, fontSize = 14.sp)
                Spacer(Modifier.width(10.dp))
                Text("Wznów: $lastName", color = TextC, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }

        if (search.isNotBlank()) {
            val found = channels.filter { "${it.name} ${it.group}".contains(search, ignoreCase = true) }
            if (found.isEmpty()) EmptyInfo("Nie znaleziono kanału „$search”.")
            else ChannelList(found, favorites, epgTick, onPick, onToggleFav)
            return@Column
        }

        when (tab) {
            0 -> {
                val favs = channels.filter { it.url in favorites }
                if (favs.isEmpty())
                    EmptyInfo("Brak ulubionych — dotknij serduszka przy kanale.")
                else ChannelList(favs, favorites, epgTick, onPick, onToggleFav)
            }
            1 -> ChannelList(channels, favorites, epgTick, onPick, onToggleFav)
            else -> {
                if (selectedGroup == null) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 160.dp),
                        contentPadding = PaddingValues(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(groups.keys.toList()) { g ->
                            val n = groups[g]?.size ?: 0
                            Column(
                                Modifier.background(Panel, RoundedCornerShape(10.dp))
                                    .tvFocusBorder()
                                    .clickable { onGroup(g) }
                                    .padding(14.dp),
                            ) {
                                Text(g, color = TextC, fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                                Text(kanalow(n), color = Dim, fontSize = 13.sp)
                            }
                        }
                    }
                } else {
                    BackHandler { onGroup(null) }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { onGroup(null) }) {
                            Icon(Icons.Filled.KeyboardArrowLeft, "Wstecz", tint = Accent)
                        }
                        Text(selectedGroup, color = TextC, fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold)
                    }
                    ChannelList(groups[selectedGroup] ?: emptyList(),
                        favorites, epgTick, onPick, onToggleFav)
                }
            }
        }
    }
}

@Composable
fun EmptyInfo(msg: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(msg, color = Dim, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun ChannelList(
    list: List<Channel>, favorites: Set<String>, epgTick: Int,
    onPick: (Channel, List<Channel>) -> Unit, onToggleFav: (Channel) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
        items(list) { ch ->
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 3.dp)
                    .background(Panel, RoundedCornerShape(10.dp))
                    .tvFocusBorder()
                    .clickable { onPick(ch, list) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ch.logo.isNotBlank()) {
                    AsyncImage(
                        model = ch.logo, contentDescription = null,
                        modifier = Modifier.size(42.dp)
                            .background(Color(0x33000000), RoundedCornerShape(6.dp))
                            .padding(3.dp),
                    )
                } else {
                    Box(Modifier.size(42.dp).background(Panel2, RoundedCornerShape(6.dp)),
                        contentAlignment = Alignment.Center) {
                        Text(ch.name.take(2).uppercase(), color = Dim,
                            fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(ch.name, color = TextC, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    if (ch.group.isNotBlank())
                        Text(ch.group, color = Dim, fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    val nowTitle = remember(epgTick, ch) { Epg.nowNext(ch).first }
                    if (nowTitle != null)
                        Text("Teraz: $nowTitle", color = Accent.copy(alpha = 0.85f),
                            fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (ch.lang != "auto")
                    Text(ch.lang.uppercase(), color = Bg, fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(Accent, RoundedCornerShape(5.dp))
                            .padding(horizontal = 5.dp, vertical = 2.dp))
                IconButton(onClick = { onToggleFav(ch) }) {
                    Icon(
                        if (ch.url in favorites) Icons.Filled.Favorite
                        else Icons.Filled.FavoriteBorder,
                        contentDescription = "Ulubione",
                        tint = if (ch.url in favorites) Danger else Dim,
                    )
                }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun PlayerScreen(
    channel: Channel, player: ExoPlayer,
    subOrig: String, subPl: String, status: String,
    subSize: Int, subPos: Int, subBg: Boolean, subColor: Int,
    epgLine: String,
    showOrig: Boolean, isFav: Boolean,
    onToggleOrig: () -> Unit, onToggleFav: () -> Unit,
    onPrev: () -> Unit, onNext: () -> Unit,
    onBack: () -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    val screenFocus = remember { FocusRequester() }

    // Kontrolki chowają się same po 4 s (działa też na TV, gdzie nie ma dotyku)
    LaunchedEffect(controlsVisible) {
        if (controlsVisible) { delay(4000); controlsVisible = false }
    }
    LaunchedEffect(Unit) { screenFocus.requestFocus() }

    // Tryb pełnoekranowy: schowaj paski systemowe na czas odtwarzania
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(screenFocus)
            .focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyUp) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionUp, Key.ChannelUp -> { onNext(); controlsVisible = true; true }
                    Key.DirectionDown, Key.ChannelDown -> { onPrev(); controlsVisible = true; true }
                    Key.DirectionLeft ->
                        if (!controlsVisible) { onPrev(); true } else false
                    Key.DirectionRight ->
                        if (!controlsVisible) { onNext(); true } else false
                    Key.DirectionCenter, Key.Enter ->
                        if (!controlsVisible) { controlsVisible = true; true } else false
                    Key.MediaPlayPause -> {
                        player.playWhenReady = !player.playWhenReady; true
                    }
                    else -> false
                }
            }
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = true
                    controllerShowTimeoutMs = 3500
                    isFocusable = false
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { v ->
                            if (v == View.VISIBLE) controlsVisible = true
                        }
                    )
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )

        // Pasek górny — widoczny razem z kontrolkami odtwarzacza
        if (controlsVisible)
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack) { Text("‹", color = Accent, fontSize = 22.sp) }
                Text(channel.name, color = TextC, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                IconButton(onClick = onPrev) {
                    Icon(Icons.Filled.KeyboardArrowLeft, "Poprzedni", tint = TextC)
                }
                IconButton(onClick = onNext) {
                    Icon(Icons.Filled.KeyboardArrowRight, "Następny", tint = TextC)
                }
                IconButton(onClick = onToggleFav) {
                    Icon(if (isFav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        "Ulubione", tint = if (isFav) Danger else TextC)
                }
                TextButton(onClick = onToggleOrig) {
                    Text("Or.", color = if (showOrig) Accent else Dim,
                        fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (epgLine.isNotBlank()) {
                Text(
                    epgLine, color = OnTopBar, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp)
                        .background(Color(0x66000000), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }

        if (status.isNotBlank()) {
            Text(
                status, color = TextC, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomEnd)
                    .navigationBarsPadding().padding(10.dp)
                    .background(Color(0x99000000), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }

        // Napisy
        val bottomPad = when (subPos) { 1 -> 110.dp; 2 -> 200.dp; 3 -> 8.dp; else -> 46.dp }
        val subShadow = TextStyle(shadow = Shadow(Color.Black, Offset(0f, 2f), blurRadius = 8f))
        val bgOrig = if (subBg) Color(0x73000000) else Color.Transparent
        val bgPl = if (subBg) Color(0x80000000) else Color.Transparent
        Column(
            Modifier.align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = bottomPad, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (subOrig.isNotBlank()) {
                Text(
                    subOrig, color = Color(0xFFCFD8E3),
                    fontSize = (subSize * 2 / 3).coerceAtLeast(12).sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .background(bgOrig, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                )
                Spacer(Modifier.height(5.dp))
            }
            if (subPl.isNotBlank()) {
                Text(
                    subPl, color = Color(subColor), fontSize = subSize.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    lineHeight = (subSize + 6).sp, style = subShadow,
                    modifier = Modifier
                        .background(bgPl, RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 6.dp))
}

@Composable
fun SettingsDialog(
    prefs: Prefs,
    sources: List<Source>,
    lang: String, onLang: (String) -> Unit,
    showOrig: Boolean, onShowOrig: (Boolean) -> Unit,
    onManageLists: () -> Unit,
    onSourcesReceived: (List<Source>) -> Int,
    onClose: () -> Unit,
) {
    var gemini by remember { mutableStateOf(prefs.geminiKey) }
    var trMode by remember { mutableStateOf(prefs.trMode) }
    var subSize by remember { mutableIntStateOf(prefs.subSize) }
    var subPos by remember { mutableIntStateOf(prefs.subPos) }
    var subBg by remember { mutableStateOf(prefs.subBg) }
    var subColor by remember { mutableIntStateOf(prefs.subColor) }
    var syncMode by remember { mutableIntStateOf(0) }   // 0 nic, 1 odbiór (TV), 2 wysyłka
    var tvIp by remember { mutableStateOf("") }
    var syncMsg by remember { mutableStateOf("") }
    val langs = listOf(
        "auto" to "wykryj automatycznie", "de" to "niemiecki", "it" to "włoski",
        "en" to "angielski", "fr" to "francuski", "es" to "hiszpański",
    )

    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(onClick = {
                prefs.geminiKey = gemini.trim()
                prefs.trMode = trMode
                prefs.subSize = subSize
                prefs.subPos = subPos
                prefs.subBg = subBg
                prefs.subColor = subColor
                onClose()
            }) { Text("Zapisz") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Anuluj") } },
        title = { Text("Ustawienia") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                SectionTitle("LISTY KANAŁÓW")
                OutlinedButton(onClick = onManageLists, modifier = Modifier.fillMaxWidth()) {
                    Text(if (sources.isEmpty()) "Dodaj listę kanałów"
                         else "Zarządzaj listami (${sources.size})")
                }

                SectionTitle("TŁUMACZENIE — GEMINI")
                OutlinedTextField(
                    value = gemini, onValueChange = { gemini = it },
                    label = { Text("Klucz Gemini") },
                    placeholder = { Text("z aistudio.google.com/apikey") },
                    singleLine = true,
                )
                if (gemini.isBlank())
                    Text("Bez klucza kanały grają normalnie, ale bez tłumaczenia.",
                        color = Dim, fontSize = 12.sp)
                Text("Tryb tłumaczenia:", color = Dim, fontSize = 13.sp)
                listOf(
                    Triple("live", "Napisy na żywo",
                        "opóźnienie ok. 1–2 s, ok. 8 zł za godzinę oglądania"),
                    Triple("cheap", "Napisy oszczędne",
                        "opóźnienie ok. 4–6 s, ok. 1 zł za godzinę (Gemini Flash-Lite)"),
                    Triple("voice", "Lektor na żywo",
                        "polski głos czyta na przyciszony oryginał, ok. 8 zł za godzinę"),
                ).forEach { (code, label, hint) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { trMode = code },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = trMode == code, onClick = { trMode = code })
                        Column {
                            Text(label, fontSize = 14.sp)
                            Text(hint, color = Dim, fontSize = 12.sp)
                        }
                    }
                }
                Text("Język kanału:", color = Dim, fontSize = 13.sp)
                langs.forEach { (code, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onLang(code) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = lang == code, onClick = { onLang(code) })
                        Text(label, fontSize = 14.sp)
                    }
                }

                SectionTitle("NAPISY")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = showOrig, onCheckedChange = onShowOrig)
                    Text("Pokazuj tekst oryginalny", fontSize = 14.sp)
                }
                Text("Rozmiar: $subSize", color = Dim, fontSize = 13.sp)
                Slider(
                    value = subSize.toFloat(),
                    onValueChange = { subSize = it.toInt() },
                    valueRange = 16f..32f, steps = 15,
                )
                Text("Pozycja:", color = Dim, fontSize = 13.sp)
                val positions = listOf("przy krawędzi" to 3, "nisko" to 0, "średnio" to 1, "wysoko" to 2)
                positions.chunked(2).forEach { rowItems ->
                    Row {
                        rowItems.forEach { (label, v) ->
                            Row(
                                Modifier.weight(1f).clickable { subPos = v },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = subPos == v, onClick = { subPos = v })
                                Text(label, fontSize = 13.sp)
                            }
                        }
                    }
                }
                Text("Kolor:", color = Dim, fontSize = 13.sp)
                val colors = listOf(
                    0xFFFFE14D.toInt(), 0xFFFFFFFF.toInt(), 0xFF69F0AE.toInt(),
                    0xFF4FC3F7.toInt(), 0xFFFFB74D.toInt(),
                )
                Row {
                    colors.forEach { c ->
                        Box(
                            Modifier.padding(end = 10.dp).size(32.dp)
                                .background(Color(c), RoundedCornerShape(16.dp))
                                .clickable { subColor = c },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (subColor == c)
                                Text("✓", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = subBg, onCheckedChange = { subBg = it })
                    Text("Ciemne tło pod napisami", fontSize = 14.sp)
                }

                SectionTitle("TELEFON ↔ TELEWIZOR")
                Text("Przesyła klucz Gemini i listy Xtream, M3U i MAC w tej samej sieci Wi-Fi " +
                     "(listy z plików zostają na urządzeniu).",
                    color = Dim, fontSize = 12.sp)
                Row {
                    OutlinedButton(onClick = {
                        syncMode = if (syncMode == 1) 0 else 1
                    }, modifier = Modifier.weight(1f)) {
                        Text(if (syncMode == 1) "Zatrzymaj odbiór" else "Odbierz (TV)",
                            fontSize = 12.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = {
                        syncMode = if (syncMode == 2) 0 else 2
                    }, modifier = Modifier.weight(1f)) {
                        Text("Wyślij na TV", fontSize = 12.sp)
                    }
                }
                if (syncMode == 1) {
                    DisposableEffect(Unit) {
                        val port = SettingsSync.startReceiver { payload ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                val parts = mutableListOf<String>()
                                if (payload.gemini.isNotBlank()) {
                                    gemini = payload.gemini
                                    prefs.geminiKey = payload.gemini.trim()
                                    parts += "klucz Gemini"
                                }
                                val added = onSourcesReceived(Source.listFromJson(payload.sources))
                                if (added > 0) parts += "nowe listy: $added"
                                syncMsg = if (parts.isEmpty()) "Odebrano — wszystko już było na tym urządzeniu."
                                          else "Odebrano: ${parts.joinToString(", ")}."
                            }
                        }
                        val ip = SettingsSync.localIp()
                        syncMsg = if (port != null && ip != null)
                            "Czekam... Na telefonie: Ustawienia → Wyślij na TV → wpisz: $ip" +
                            (if (port != 8765) ":$port" else "")
                        else "Nie udało się uruchomić odbiornika"
                        onDispose { SettingsSync.stop() }
                    }
                }
                if (syncMode == 2) {
                    val scope = rememberCoroutineScope()
                    OutlinedTextField(
                        value = tvIp, onValueChange = { tvIp = it },
                        label = { Text("Adres pokazany na TV (np. 192.168.0.15)") },
                        singleLine = true,
                    )
                    Button(onClick = {
                        syncMsg = "Wysyłam..."
                        val toSend = Source.listToJson(sources.filter { it.type != Source.TYPE_FILE })
                        val key = gemini.trim()
                        scope.launch(Dispatchers.IO) {
                            val r = SettingsSync.send(tvIp, key, toSend)
                            launch(Dispatchers.Main) {
                                syncMsg = r.fold(
                                    onSuccess = { "Wysłano — sprawdź telewizor" },
                                    onFailure = { "Błąd: ${friendlyError(it)}" },
                                )
                            }
                        }
                    }) { Text("Wyślij") }
                }
                if (syncMsg.isNotBlank())
                    Text(syncMsg, color = Accent, fontSize = 13.sp)
            }
        },
    )
}
