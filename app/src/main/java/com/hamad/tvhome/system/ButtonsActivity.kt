package com.hamad.tvhome.system

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.hamad.tvhome.design.TvType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Remote button remapping: press / hold actions per button, including "open an app". */
class ButtonsActivity : ComponentActivity() {

    private data class Launchable(val pkg: String, val label: String, val icon: ImageBitmap?)

    private sealed interface Screen {
        data object Main : Screen
        data class Pick(val code: Int, val hold: Boolean) : Screen
        data class PickApp(val code: Int, val hold: Boolean) : Screen
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = RemoteButtons(this)
        setContent {
            var version by remember { mutableIntStateOf(0) }
            var screen by remember { mutableStateOf<Screen>(Screen.Main) }
            var apps by remember { mutableStateOf<List<Launchable>?>(null) }
            LaunchedEffect(Unit) { apps = withContext(Dispatchers.Default) { loadApps() } }

            BackHandler(enabled = screen != Screen.Main) {
                screen = when (val s = screen) {
                    is Screen.PickApp -> Screen.Pick(s.code, s.hold)
                    else -> Screen.Main
                }
            }

            Column(
                Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 80.dp, vertical = 36.dp),
            ) {
                when (val s = screen) {
                    Screen.Main -> ListScreen(store, version, apps) { code, hold -> screen = Screen.Pick(code, hold) }
                    is Screen.Pick -> PickScreen(s, store) { action ->
                        if (action == RemoteAction.OpenApp) {
                            screen = Screen.PickApp(s.code, s.hold)
                        } else {
                            store.set(s.code, s.hold, action)
                            version++
                            screen = Screen.Main
                        }
                    }
                    is Screen.PickApp -> AppScreen(s, apps) { pkg ->
                        store.setApp(s.code, s.hold, pkg)
                        version++
                        screen = Screen.Main
                    }
                }
            }
        }
    }

    override fun onPause() {
        RemoteButtons.capture = null
        super.onPause()
    }

    @Composable
    private fun ListScreen(store: RemoteButtons, version: Int, apps: List<Launchable>?, onEdit: (Int, Boolean) -> Unit) {
        var waiting by remember { mutableStateOf(false) }
        var local by remember { mutableIntStateOf(0) }
        val keys = remember(version, local) { store.keys() }
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Title("Remote Buttons", "Give any spare remote button a job — or make it open your favourite app.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Item(
                    if (waiting) "Press the button now…  (Back cancels)" else "+  Add a button",
                    modifier = Modifier.focusRequester(first),
                ) {
                    waiting = true
                    RemoteButtons.capture = { code ->
                        if (code !in store.keys()) {
                            store.set(code, false, RemoteAction.None)
                            store.set(code, true, RemoteAction.None)
                        }
                        waiting = false
                        local++
                        onEdit(code, false)
                    }
                }
            }
            items(keys, key = { it }) { code ->
                val name = keyName(code)
                Spacer(Modifier.height(10.dp))
                BasicText(name, style = TvType.Caption1.copy(color = Color(0x99FFFFFF)), modifier = Modifier.padding(start = 6.dp, bottom = 4.dp))
                listOf(false, true).forEach { hold ->
                    val action = remember(version, local) { store.get(code, hold) }
                    val value = if (action == RemoteAction.OpenApp) {
                        val pkg = store.app(code, hold)
                        "Open " + (apps?.firstOrNull { it.pkg == pkg }?.label ?: pkg ?: "app")
                    } else action.label
                    Item(if (hold) "Hold" else "Press", value = value) { onEdit(code, hold) }
                    Spacer(Modifier.height(6.dp))
                }
                Item("Remove $name", danger = true) { store.remove(code); local++ }
            }
            item {
                Spacer(Modifier.height(16.dp))
                val large = remember(version, local) { store.largeCursor }
                Item("Cursor size", value = if (large) "Large" else "Normal") { store.largeCursor = !large; local++ }
            }
        }
    }

    @Composable
    private fun PickScreen(s: Screen.Pick, store: RemoteButtons, onPick: (RemoteAction) -> Unit) {
        val current = remember(s) { store.get(s.code, s.hold) }
        val first = remember { FocusRequester() }
        LaunchedEffect(s) { runCatching { first.requestFocus() } }
        Title("${keyName(s.code)} · ${if (s.hold) "Hold" else "Press"}", "Choose what this button does.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(RemoteAction.entries.toList(), key = { it.name }) { action ->
                val mod = if (action == current) Modifier.focusRequester(first) else Modifier
                Item(
                    (if (action == current) "✓  " else "     ") + action.label,
                    value = if (action == RemoteAction.OpenApp) "Choose app ›" else null,
                    modifier = mod,
                ) { onPick(action) }
            }
        }
    }

    @Composable
    private fun AppScreen(s: Screen.PickApp, apps: List<Launchable>?, onPick: (String) -> Unit) {
        val first = remember { FocusRequester() }
        Title("Open which app?", "${keyName(s.code)} · ${if (s.hold) "Hold" else "Press"}")
        if (apps == null) {
            BasicText("Loading apps…", style = TvType.Body.copy(color = Color.White))
            return
        }
        LaunchedEffect(apps) { runCatching { first.requestFocus() } }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(apps, key = { it.pkg }) { app ->
                Item(
                    app.label,
                    icon = app.icon,
                    modifier = if (app == apps.first()) Modifier.focusRequester(first) else Modifier,
                ) { onPick(app.pkg) }
            }
        }
    }

    @Composable
    private fun Title(title: String, subtitle: String) {
        BasicText(title, style = TvType.Headline.copy(color = Color.White))
        Spacer(Modifier.height(4.dp))
        BasicText(subtitle, style = TvType.Subhead.copy(color = Color(0x99FFFFFF)))
        Spacer(Modifier.height(20.dp))
    }

    @Composable
    private fun Item(
        text: String,
        modifier: Modifier = Modifier,
        value: String? = null,
        icon: ImageBitmap? = null,
        danger: Boolean = false,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val fg = when {
            focused -> Color.Black
            danger -> Color(0xFFFF453A)
            else -> Color.White
        }
        Row(
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (focused) Color.White else Color(0xFF1C1C1E))
                .onFocusChanged { focused = it.isFocused }
                .clickable(interactionSource = null, indication = null, onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Image(icon, contentDescription = null, modifier = Modifier.size(32.dp).clip(RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(14.dp))
            }
            BasicText(text, style = TvType.Body.copy(color = fg), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (value != null) {
                BasicText(value, style = TvType.Body.copy(color = if (focused) Color(0x99000000) else Color(0x99FFFFFF)), maxLines = 1)
            }
        }
    }

    private fun keyName(code: Int) = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
        .replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }

    private fun loadApps(): List<Launchable> {
        val pm = packageManager
        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        )
        return intents.flatMap { runCatching { pm.queryIntentActivities(it, 0) }.getOrDefault(emptyList()) }
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName != packageName }
            .map { ri ->
                Launchable(
                    pkg = ri.activityInfo.packageName,
                    label = ri.loadLabel(pm).toString(),
                    icon = runCatching { iconOf(ri.loadIcon(pm)) }.getOrNull(),
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun iconOf(d: Drawable): ImageBitmap = d.toBitmap(96, 96).asImageBitmap()
}
