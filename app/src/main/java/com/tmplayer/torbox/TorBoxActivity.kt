package com.tmplayer.torbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tmplayer.data.FormFactor
import com.tmplayer.data.guardedLifecycleScope as lifecycleScope
import com.tmplayer.ui.components.BrandLockup
import com.tmplayer.ui.components.BrandSize
import com.tmplayer.ui.components.TmAlertDialog
import com.tmplayer.ui.components.TmButton
import com.tmplayer.ui.components.TmSecondaryButton
import com.tmplayer.ui.i18n.LocalStrings
import com.tmplayer.ui.icons.TmIcons
import com.tmplayer.ui.settings.SendLogsButton
import com.tmplayer.ui.theme.Corner
import com.tmplayer.ui.theme.SyncSystemBars
import com.tmplayer.ui.theme.TMPlayerTheme
import com.tmplayer.ui.theme.Tone
import com.tmplayer.ui.theme.focusRing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** TorBox account settings. Media discovery and playback are part of the shared Home experience. */
class TorBoxActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            val lock = runCatching { com.tmplayer.data.SettingsStore(this@TorBoxActivity).appLock.first() }.getOrNull()
            if (lock == null || (lock.onOpen && lock.pinSet && !com.tmplayer.data.AppLockSession.unlocked.value)) {
                startActivity(android.content.Intent(this@TorBoxActivity, com.tmplayer.MainActivity::class.java))
                finish()
            } else setContent {
                TMPlayerTheme {
                    SyncSystemBars()
                    TorBoxScreen(onBack = ::finish)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (com.tmplayer.data.AppLockSession.unlocked.value) return
        lifecycleScope.launch {
            val lock = runCatching { com.tmplayer.data.SettingsStore(this@TorBoxActivity).appLock.first() }.getOrNull()
            if (lock == null || (lock.pinSet && lock.onOpen && !com.tmplayer.data.AppLockSession.unlocked.value)) {
                startActivity(android.content.Intent(this@TorBoxActivity, com.tmplayer.MainActivity::class.java))
                finish()
            }
        }
    }
}

@Composable
internal fun TorBoxScreen(onBack: () -> Unit, model: TorBoxViewModel = viewModel()) {
    val state by model.state.collectAsState()
    val strings = LocalStrings.current
    val context = LocalContext.current
    val tv = FormFactor.isTv(context)
    val first = remember { FocusRequester() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focusedInitially by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var disconnecting by remember { mutableStateOf(false) }
    fun text(key: String) = strings.text("torbox.$key")

    LaunchedEffect(tv, windowFocused) {
        if (tv && windowFocused && !focusedInitially) {
            repeat(3) {
                withFrameNanos { }
                if (first.requestFocus()) {
                    focusedInitially = true
                    return@LaunchedEffect
                }
            }
        }
    }

    val cardShape = RoundedCornerShape(Corner.Large)

    Box(Modifier.fillMaxSize().background(Tone.background)) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = if (tv) 48.dp else 20.dp),
            contentPadding = PaddingValues(vertical = if (tv) 27.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (!tv) {
                                IconButton(onClick = onBack, modifier = Modifier.focusRequester(first)) {
                                    Icon(TmIcons.ArrowBack, contentDescription = strings.commonBack, tint = Tone.text)
                                }
                            }
                            BrandLockup(size = BrandSize.Small)
                        }
                        if (tv) {
                            TmSecondaryButton(onClick = onBack, modifier = Modifier.focusRequester(first)) {
                                Text(strings.commonBack)
                            }
                        }
                    }
                    Text(
                        text("title"),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Tone.text,
                    )
                    Text(
                        strings.torboxSubtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tone.muted,
                    )
                }
            }

            if (state.busy) item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(Tone.surface)
                        .border(1.dp, Tone.outline, cardShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().clip(CircleShape),
                        color = Tone.accent,
                        trackColor = Tone.surfaceHigh,
                    )
                    TextButton(onClick = model::cancel) {
                        Text(strings.commonCancel, color = Tone.accent)
                    }
                }
            }

            state.error?.let { reason ->
                item {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(Tone.danger.copy(alpha = 0.12f))
                            .border(1.dp, Tone.danger.copy(alpha = 0.5f), cardShape)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text("error_$reason"),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = Tone.danger,
                        )
                        SendLogsButton()
                    }
                }
            }

            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(Tone.surface)
                        .border(1.dp, Tone.outline, cardShape)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (state.connected) Tone.accent else Tone.muted),
                        )
                        Text(
                            text(if (state.connected) "connected" else "disconnected"),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Tone.text,
                        )
                    }
                    state.account?.let { account ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(Corner.Medium))
                                .background(Tone.surfaceHigh)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (account.email.isNotBlank()) {
                                Text(account.email, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = Tone.text)
                            }
                            if (account.plan.isNotBlank()) {
                                Text(text("plan") + ": " + account.plan, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                            }
                            if (account.expires.isNotBlank()) {
                                Text(text("expires") + ": " + account.expires, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                            }
                        }
                    }

                    var fieldFocused by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { if (it.length <= 512) draft = it },
                        label = { Text(text("api_key")) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        enabled = !state.busy,
                        shape = RoundedCornerShape(Corner.Medium),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Tone.accent,
                            unfocusedBorderColor = Tone.outline,
                            focusedTextColor = Tone.text,
                            unfocusedTextColor = Tone.text,
                            focusedLabelColor = Tone.accent,
                            unfocusedLabelColor = Tone.muted,
                            cursorColor = Tone.accent,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { fieldFocused = it.isFocused }
                            .focusRing(fieldFocused, RoundedCornerShape(Corner.Medium)),
                    )

                    Spacer(Modifier.height(2.dp))
                    TmButton(
                        onClick = { model.connect(draft) { draft = "" } },
                        enabled = !state.busy && draft.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text(if (state.connected) "replace_key" else "connect"))
                    }
                    if (state.connected) {
                        TmSecondaryButton(
                            onClick = model::refresh,
                            enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text("refresh"))
                        }
                        TmButton(
                            onClick = { disconnecting = true },
                            enabled = !state.busy,
                            destructive = true,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text("disconnect"))
                        }
                    } else if (state.error == "storage") {
                        TmButton(
                            onClick = { disconnecting = true },
                            enabled = !state.busy,
                            destructive = true,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text("disconnect"))
                        }
                    }
                }
            }
        }
    }

    if (disconnecting) TmAlertDialog(
        onDismissRequest = { disconnecting = false },
        title = { Text(text("disconnect"), color = Tone.text) },
        text = { Text(text("disconnect_detail"), color = Tone.muted) },
        confirmButton = {
            TmButton(
                destructive = true,
                onClick = {
                    disconnecting = false
                    draft = ""
                    model.disconnect()
                },
            ) { Text(text("disconnect")) }
        },
        dismissButton = {
            TmSecondaryButton(onClick = { disconnecting = false }) { Text(strings.commonCancel) }
        },
    )
}
