package com.hamad.tvhome.system

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.hamad.tvhome.design.TvType

class ButtonsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = RemoteButtons(this)
        setContent {
            var version by remember { mutableIntStateOf(0) }
            var waiting by remember { mutableStateOf(false) }
            val keys = remember(version) { store.keys() }
            Column(
                Modifier.fillMaxSize().background(Color.Black).verticalScroll(rememberScrollState())
                    .padding(horizontal = 80.dp, vertical = 40.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText("Remote Buttons", style = TvType.Body.copy(color = Color.White))
                Item(if (waiting) "Press the button now (Back cancels)" else "Add a button") {
                    waiting = true
                    RemoteButtons.capture = { code ->
                        if (code !in store.keys()) {
                            store.set(code, false, RemoteAction.Mouse)
                            store.set(code, true, RemoteAction.None)
                        }
                        waiting = false
                        version++
                    }
                }
                keys.forEach { code ->
                    val name = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ')
                    val clip = remember(version) { store.get(code, false) == RemoteAction.Clipboard }
                    listOf(false, true).forEach { hold ->
                        // A Clipboard button uses press, double press and hold itself.
                        if (hold && clip) {
                            BasicText(
                                "   Press copies · double-press pastes · hold selects text (◀ ▶ ▲ ▼ adjust, OK copies)",
                                style = TvType.Body.copy(color = Color.White.copy(alpha = 0.6f)),
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                            return@forEach
                        }
                        val action = remember(version) { store.get(code, hold) }
                        Item("$name, ${if (hold) "hold" else "press"}: ${action.label}") {
                            store.set(code, hold, RemoteAction.entries[(action.ordinal + 1) % RemoteAction.entries.size])
                            version++
                        }
                        if (action == RemoteAction.OpenApp) {
                            val chosen = store.app(code, hold)
                            Item("   ${if (hold) "Hold" else "Press"} opens: ${launchable.firstOrNull { it.first == chosen }?.second ?: "tap to choose"}") {
                                val i = launchable.indexOfFirst { it.first == chosen }
                                launchable.getOrNull((i + 1) % launchable.size.coerceAtLeast(1))?.let { store.setApp(code, hold, it.first) }
                                version++
                            }
                        }
                    }
                    Item("Remove $name") { store.remove(code); version++ }
                }
                val large = remember(version) { store.largeCursor }
                Item("Cursor size: ${if (large) "Large" else "Normal"}") { store.largeCursor = !large; version++ }
            }
        }
    }

    /** Installed apps a button can open, by name. */
    private val launchable: List<Pair<String, String>> by lazy {
        listOf(android.content.Intent.CATEGORY_LEANBACK_LAUNCHER, android.content.Intent.CATEGORY_LAUNCHER)
            .flatMap { packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(it), 0) }
            .distinctBy { it.activityInfo.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .sortedBy { it.second.lowercase() }
    }

    override fun onPause() {
        RemoteButtons.capture = null
        super.onPause()
    }

    @Composable
    private fun Item(text: String, onClick: () -> Unit) {
        var focused by remember { mutableStateOf(false) }
        BasicText(
            text,
            style = TvType.Body.copy(color = if (focused) Color.Black else Color.White),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(if (focused) Color.White else Color(0xFF1C1C1E))
                .onFocusChanged { focused = it.isFocused }
                .clickable(interactionSource = null, indication = null, onClick = onClick)
                .padding(16.dp),
        )
    }
}
