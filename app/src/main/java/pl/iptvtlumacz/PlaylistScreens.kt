package pl.iptvtlumacz

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------- wspólne elementy

@Composable
fun ScreenHeader(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().background(TopBar).statusBarsPadding()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Filled.ArrowBack, "Wstecz", tint = Color.White)
        }
        Text(
            title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        actions()
    }
}

@Composable
fun TypeBadge(label: String, active: Boolean = true) {
    Text(
        label.uppercase(), color = Bg, fontSize = 10.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier
            .background(if (active) Accent else Dim, RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Trzy kafelki: Xtream Codes, link M3U, plik M3U. */
@Composable
fun AddSourceTiles(onAdd: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AddTile("XC", "Xtream Codes", "Serwer, login i hasło od dostawcy IPTV") {
            onAdd(Source.TYPE_XTREAM)
        }
        AddTile("URL", "Link M3U", "Adres internetowy playlisty (http://…)") {
            onAdd(Source.TYPE_M3U)
        }
        AddTile("PLIK", "Plik M3U", "Playlista zapisana w pamięci urządzenia") {
            onAdd(Source.TYPE_FILE)
        }
        AddTile("MAC", "Portal MAC (Stalker)", "Adres portalu i adres MAC dekodera") {
            onAdd(Source.TYPE_STALKER)
        }
    }
}

@Composable
private fun AddTile(badge: String, title: String, desc: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(Panel, RoundedCornerShape(12.dp))
            .tvFocusBorder(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(46.dp).background(Panel2, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(badge, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = TextC, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(desc, color = Dim, fontSize = 13.sp)
        }
        Text("+", color = Accent, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    }
}

/** Ekran startowy, gdy nie ma jeszcze żadnej listy. */
@Composable
fun WelcomeAdd(onAdd: (String) -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Dodaj listę kanałów", color = TextC, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(
            "Wybierz, w jakiej formie dostałeś dostęp od swojego dostawcy IPTV. " +
                "Możesz dodać kilka list i przełączać się między nimi.",
            color = Dim, fontSize = 14.sp,
        )
        AddSourceTiles(onAdd)
        Spacer(Modifier.height(4.dp))
        Text(
            "Na telewizorze? Zamiast wpisywać dane pilotem, prześlij je z telefonu: " +
                "Ustawienia → Odbierz (TV).",
            color = Dim, fontSize = 13.sp,
        )
        TextButton(onClick = onOpenSettings) { Text("Otwórz ustawienia", color = Accent) }
    }
}

private fun summary(s: Source): String {
    if (s.updated <= 0L) return "Jeszcze nie wczytana"
    val d = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(s.updated))
    return "${kanalow(s.count)} • odświeżono $d"
}

// ---------------------------------------------------------------- lista list

@Composable
fun PlaylistsScreen(
    sources: List<Source>,
    activeId: String,
    loadingId: String?,
    onBack: () -> Unit,
    onOpen: (Source) -> Unit,
    onRefresh: (Source) -> Unit,
    onEdit: (Source) -> Unit,
    onDelete: (Source) -> Unit,
    onAdd: (String) -> Unit,
) {
    BackHandler(onBack = onBack)
    var confirmDelete by remember { mutableStateOf<Source?>(null) }

    Column(Modifier.fillMaxSize().background(Bg)) {
        ScreenHeader("Listy kanałów", onBack)
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (sources.isEmpty()) item {
                Text(
                    "Nie masz jeszcze żadnej listy. Dodaj pierwszą poniżej.",
                    color = Dim, fontSize = 14.sp,
                )
            }
            items(sources) { s ->
                SourceCard(
                    s = s,
                    active = s.id == activeId,
                    loading = s.id == loadingId,
                    onOpen = { onOpen(s) },
                    onRefresh = { onRefresh(s) },
                    onEdit = { onEdit(s) },
                    onDelete = { confirmDelete = s },
                )
            }
            item {
                Spacer(Modifier.height(6.dp))
                Text(
                    "DODAJ LISTĘ", color = Dim, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                AddSourceTiles(onAdd)
            }
        }
    }

    confirmDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Usunąć listę?") },
            text = { Text("„${s.name}” zniknie z aplikacji. Ulubione kanały zostaną zapamiętane.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = null; onDelete(s) }) {
                    Text("Usuń", color = Danger)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Anuluj") } },
        )
    }
}

@Composable
private fun SourceCard(
    s: Source,
    active: Boolean,
    loading: Boolean,
    onOpen: () -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth()
            .background(Panel, shape)
            .border(if (active) 2.dp else 0.dp, if (active) Accent else Color.Transparent, shape)
            .tvFocusBorder(shape)
            .clickable(onClick = onOpen)
            .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TypeBadge(s.typeLabel)
            Spacer(Modifier.width(8.dp))
            Text(
                s.name, color = TextC, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (active) Text(
                "OGLĄDASZ", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(summary(s), color = Dim, fontSize = 13.sp)
        if (s.info.isNotBlank()) Text(s.info, color = Dim, fontSize = 12.sp)
        if (loading) LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, end = 6.dp), color = Accent,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onRefresh, enabled = !loading) {
                Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Odśwież")
            }
            TextButton(onClick = onEdit) {
                Icon(Icons.Filled.Edit, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Edytuj")
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, null, Modifier.size(18.dp), tint = Danger)
                Spacer(Modifier.width(4.dp))
                Text("Usuń", color = Danger)
            }
        }
    }
}

// ---------------------------------------------------------------- dodawanie / edycja

@Composable
private fun Chip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .background(if (selected) Accent.copy(alpha = 0.18f) else Panel, shape)
            .border(1.dp, if (selected) Accent else Panel2, shape)
            .tvFocusBorder(shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = if (selected) Accent else TextC, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
        )
    }
}

@Composable
private fun Hint(text: String, color: Color = Dim) {
    Text(text, color = color, fontSize = 12.5.sp)
}

/**
 * Formularz listy. Zapis = sprawdzenie połączenia i wczytanie kanałów;
 * dopiero gdy się uda, lista trafia na listę źródeł.
 */
@Composable
fun SourceEditScreen(
    initial: Source?,
    initialType: String,
    saving: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onSave: (draft: Source, filePicked: Boolean) -> Unit,
) {
    BackHandler(onBack = onCancel)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = remember { initial?.id ?: Source.newId() }

    var type by remember { mutableStateOf(initial?.type ?: initialType) }
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var m3uUrl by remember { mutableStateOf(if (initial?.type == Source.TYPE_M3U) initial?.url ?: "" else "") }
    var server by remember { mutableStateOf(if (initial?.type == Source.TYPE_XTREAM) initial?.url ?: "" else "") }
    var user by remember { mutableStateOf(if (initial?.type == Source.TYPE_XTREAM) initial?.user ?: "" else "") }
    var portal by remember { mutableStateOf(if (initial?.type == Source.TYPE_STALKER) initial?.url ?: "" else "") }
    var mac by remember { mutableStateOf(if (initial?.type == Source.TYPE_STALKER) initial?.user ?: "" else "00:1A:79:") }
    var pass by remember { mutableStateOf(initial?.pass ?: "") }
    var showPass by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf(initial?.format ?: "auto") }
    var epg by remember { mutableStateOf(initial?.epgUrl ?: "") }
    var ua by remember { mutableStateOf(initial?.userAgent ?: "") }
    var advanced by remember {
        mutableStateOf(!initial?.epgUrl.isNullOrBlank() || !initial?.userAgent.isNullOrBlank())
    }
    var pickedName by remember { mutableStateOf<String?>(null) }
    var pickedCount by remember { mutableIntStateOf(0) }
    var pickMsg by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    val hasExistingFile = initial?.type == Source.TYPE_FILE

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            picking = true
            pickMsg = null
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching { SourceStore.importToTemp(context, uri, id) }
                }
                picking = false
                val ok = r.getOrNull()
                if (ok != null) {
                    pickedCount = ok.first
                    pickedName = ok.second
                } else {
                    pickedName = null
                    pickMsg = friendlyError(r.exceptionOrNull())
                }
            }
        }
    }

    val detected = if (type == Source.TYPE_M3U) Xtream.fromLink(m3uUrl) else null
    val canSave = !saving && !picking && when (type) {
        Source.TYPE_XTREAM -> server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()
        Source.TYPE_M3U -> m3uUrl.isNotBlank()
        Source.TYPE_STALKER -> portal.isNotBlank() && Stalker.normalizeMac(mac) != null
        else -> pickedName != null || hasExistingFile
    }

    fun submit() {
        val fileName = pickedName?.substringBeforeLast('.')
        val draft = Source(
            id = id,
            name = name.trim().ifBlank { if (type == Source.TYPE_FILE) fileName ?: "" else "" },
            type = type,
            url = when (type) {
                Source.TYPE_XTREAM -> server.trim()
                Source.TYPE_M3U -> m3uUrl.trim()
                Source.TYPE_STALKER -> portal.trim()
                else -> ""
            },
            user = when (type) {
                Source.TYPE_XTREAM -> user.trim()
                Source.TYPE_STALKER -> Stalker.normalizeMac(mac) ?: mac.trim()
                else -> ""
            },
            pass = if (type == Source.TYPE_XTREAM) pass.trim() else "",
            epgUrl = epg.trim(),
            userAgent = ua.trim(),
            format = format,
            count = initial?.count ?: 0,
            updated = initial?.updated ?: 0,
            info = initial?.info ?: "",
        )
        onSave(draft, pickedName != null)
    }

    Column(Modifier.fillMaxSize().background(Bg).imePadding()) {
        ScreenHeader(if (initial == null) "Dodaj listę" else "Edytuj listę", onCancel)

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Rodzaj", color = Dim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Xtream", type == Source.TYPE_XTREAM, Modifier.weight(1f)) {
                    type = Source.TYPE_XTREAM
                }
                Chip("Link M3U", type == Source.TYPE_M3U, Modifier.weight(1f)) {
                    type = Source.TYPE_M3U
                }
                Chip("Plik", type == Source.TYPE_FILE, Modifier.weight(1f)) {
                    type = Source.TYPE_FILE
                }
                Chip("MAC", type == Source.TYPE_STALKER, Modifier.weight(1f)) {
                    type = Source.TYPE_STALKER
                }
            }

            when (type) {
                Source.TYPE_XTREAM -> {
                    Hint(
                        "Dane znajdziesz w wiadomości od dostawcy IPTV: adres serwera " +
                            "(zwykle z portem, np. http://serwer.tv:8080), nazwa użytkownika i hasło."
                    )
                    OutlinedTextField(
                        value = server, onValueChange = { server = it },
                        label = { Text("Adres serwera") },
                        placeholder = { Text("http://serwer.tv:8080") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    OutlinedTextField(
                        value = user, onValueChange = { user = it },
                        label = { Text("Nazwa użytkownika") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = pass, onValueChange = { pass = it },
                        label = { Text("Hasło") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (showPass) VisualTransformation.None
                        else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            TextButton(onClick = { showPass = !showPass }) {
                                Text(if (showPass) "Ukryj" else "Pokaż", fontSize = 12.sp)
                            }
                        },
                    )
                    Text("Format strumienia", color = Dim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("Automatycznie", format == "auto", Modifier.weight(1f)) { format = "auto" }
                        Chip("TS", format == "ts", Modifier.weight(1f)) { format = "ts" }
                        Chip("HLS", format == "m3u8", Modifier.weight(1f)) { format = "m3u8" }
                    }
                    Hint("Jeśli kanały nie chcą się uruchamiać, spróbuj zmienić format.")
                }

                Source.TYPE_STALKER -> {
                    Hint(
                        "Portal MAC (Stalker, MAG) — dostawca przypisuje dostęp do adresu MAC. " +
                            "Podaj adres portalu (zwykle kończy się na /c/) i adres MAC, " +
                            "który zarejestrowałeś u dostawcy."
                    )
                    OutlinedTextField(
                        value = portal, onValueChange = { portal = it },
                        label = { Text("Adres portalu") },
                        placeholder = { Text("http://portal.tv:8080/c/") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    OutlinedTextField(
                        value = mac, onValueChange = { mac = it },
                        label = { Text("Adres MAC") },
                        placeholder = { Text("00:1A:79:12:34:56") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        isError = mac.length >= 12 && Stalker.normalizeMac(mac) == null,
                    )
                    val okMac = Stalker.normalizeMac(mac)
                    if (okMac != null) Hint("MAC: $okMac", Accent)
                    else Hint("12 znaków szesnastkowych, np. 00:1A:79:12:34:56 (dwukropki opcjonalne).")
                    Hint(
                        "Jeden MAC zwykle działa tylko na jednym urządzeniu naraz — nie oglądaj " +
                            "jednocześnie na telefonie i telewizorze z tym samym adresem."
                    )
                }

                Source.TYPE_M3U -> {
                    Hint("Wklej link do playlisty od dostawcy.")
                    OutlinedTextField(
                        value = m3uUrl, onValueChange = { m3uUrl = it },
                        label = { Text("Adres listy M3U") },
                        placeholder = { Text("http://…") },
                        modifier = Modifier.fillMaxWidth(), maxLines = 3,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    if (detected != null) Hint(
                        "Rozpoznano link Xtream Codes (użytkownik: ${detected.user}). " +
                            "Zapiszę go jako konto Xtream — z kategoriami dostawcy, programem TV " +
                            "i datą ważności konta.",
                        Accent,
                    )
                }

                else -> {
                    Hint(
                        "Wybierz plik .m3u lub .m3u8 z pamięci urządzenia. Aplikacja zapisze jego " +
                            "kopię, więc oryginał możesz potem usunąć."
                    )
                    OutlinedButton(
                        onClick = {
                            try {
                                picker.launch(arrayOf("*/*"))
                            } catch (e: ActivityNotFoundException) {
                                pickMsg = "To urządzenie nie ma menedżera plików — dodaj listę " +
                                    "linkiem albo prześlij ją z telefonu."
                            }
                        },
                        enabled = !picking,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            when {
                                picking -> "Sprawdzam plik…"
                                pickedName != null -> "Wybierz inny plik"
                                hasExistingFile -> "Podmień plik"
                                else -> "Wybierz plik…"
                            }
                        )
                    }
                    when {
                        pickedName != null -> Hint("Wybrano: $pickedName — ${kanalow(pickedCount)}", Accent)
                        hasExistingFile -> Hint("Zapisany plik zostaje, dopóki nie wybierzesz nowego.")
                    }
                    pickMsg?.let { Hint(it, Danger) }
                }
            }

            OutlinedTextField(
                value = name, onValueChange = { name = it },
                label = { Text("Nazwa listy (opcjonalnie)") },
                placeholder = { Text("np. Plusx, Niemieckie, Sport") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )

            TextButton(onClick = { advanced = !advanced }) {
                Text(if (advanced) "Ukryj opcje zaawansowane ▴" else "Opcje zaawansowane ▾", color = Accent)
            }
            if (advanced) {
                OutlinedTextField(
                    value = epg, onValueChange = { epg = it },
                    label = { Text("Adres programu TV (EPG)") },
                    placeholder = { Text("puste = z listy / od dostawcy") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    value = ua, onValueChange = { ua = it },
                    label = { Text("User-Agent") },
                    placeholder = { Text("puste = domyślny") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Hint("User-Agent podaj tylko, jeśli dostawca go wymaga (np. kanały nie startują).")
            }

            if (error != null) {
                Text(
                    error, color = Color(0xFFFFD6DC), fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth()
                        .background(Danger.copy(alpha = 0.22f), RoundedCornerShape(8.dp))
                        .padding(12.dp),
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().background(Panel).navigationBarsPadding().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Anuluj") }
            Button(onClick = { submit() }, enabled = canSave, modifier = Modifier.weight(1f)) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Sprawdzam…")
                } else Text("Sprawdź i zapisz")
            }
        }
    }
}
