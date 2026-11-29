package com.guna.screenrecorder.ui

import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.guna.screenrecorder.settings.Quality
import com.guna.screenrecorder.settings.RecordingSettings
import com.guna.screenrecorder.settings.Resolution
import com.guna.screenrecorder.settings.SettingsStore

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by remember { SettingsStore.settings(context) }.collectAsStateWithLifecycle()
    fun change(update: (RecordingSettings) -> RecordingSettings) = SettingsStore.update(context, update)

    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canOverlay = Settings.canDrawOverlays(context) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Section("Video")
            Label("Resolution")
            Segmented(Resolution.entries, settings.resolution, { it.label }) { value ->
                change { it.copy(resolution = value) }
            }
            Hint(
                if (settings.resolution == Resolution.FULL) "The screen's own size: sharpest, biggest files."
                else "The shorter side of the video. Phones that can't record this size use the nearest one they can.",
            )

            Label("Frame rate")
            Segmented(listOf(30, 60), settings.fps, { "$it fps" }) { value -> change { it.copy(fps = value) } }
            Hint("60 fps is smoother for games but makes files about twice as big.")

            Label("Quality")
            Segmented(Quality.entries, settings.quality, { it.label }) { value -> change { it.copy(quality = value) } }
            Hint(settings.quality.hint)

            Section("Sound")
            SwitchRow(
                title = "Microphone",
                detail = "Records your voice.",
                checked = settings.mic,
            ) { value -> change { it.copy(mic = value) } }
            SwitchRow(
                title = "Phone's own sound",
                detail = "Sound from apps and games. Android doesn't let apps record notification, " +
                    "ringtone or alarm sounds, calls, or apps that protect their sound. Turn on the " +
                    "microphone to catch notification sounds through the speaker.",
                checked = settings.phoneSound,
            ) { value -> change { it.copy(phoneSound = value) } }

            Section("Controls")
            SwitchRow(
                title = "Floating button",
                detail = "Pause and stop from over other apps. While recording it shrinks to a faint " +
                    "dot (tap it for the controls) and stays where you last put it. It still shows " +
                    "in the video; to keep it out, pick “A single app” when Android asks, " +
                    "or turn this off and use the notification.",
                checked = settings.floatingButton,
            ) { value -> change { it.copy(floatingButton = value) } }
            if (settings.floatingButton && !canOverlay) {
                Text(
                    "Needs permission to display over other apps.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { openOverlaySettings(context) }) { Text("Allow display over other apps") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(label(option), maxLines = 1) }
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}
