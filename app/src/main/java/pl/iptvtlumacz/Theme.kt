package pl.iptvtlumacz

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val Bg = Color(0xFF0B0F14)
internal val Panel = Color(0xFF1B222C)
internal val Panel2 = Color(0xFF232C38)
internal val TopBar = Color(0xFF1E4976)
internal val TextC = Color(0xFFDBE4EE)
internal val Dim = Color(0xFF8B9AAC)
internal val Accent = Color(0xFF4FC3F7)
internal val Danger = Color(0xFFE0526A)
internal val OnTopBar = Color(0xFFB9C7D6)

/** Błękitna ramka wokół elementu zaznaczonego pilotem (Android TV). */
@Composable
fun Modifier.tvFocusBorder(shape: RoundedCornerShape = RoundedCornerShape(10.dp)): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .border(if (focused) 2.dp else 0.dp, if (focused) Accent else Color.Transparent, shape)
}
