package com.guna.screenrecorder.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.format.Formatter
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.guna.screenrecorder.data.Recording
import com.guna.screenrecorder.data.Recordings
import com.guna.screenrecorder.record.RecorderService
import com.guna.screenrecorder.record.RecorderState
import com.guna.screenrecorder.record.RecorderStatus
import com.guna.screenrecorder.record.formatDuration
import com.guna.screenrecorder.settings.SettingsStore
import com.guna.screenrecorder.ui.theme.RecordRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val settings by remember { SettingsStore.settings(context) }.collectAsStateWithLifecycle()
    val status by RecorderState.status.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var reloadKey by remember { mutableIntStateOf(0) }
    var recordings by remember { mutableStateOf<List<Recording>?>(null) }
    var askDelete by remember { mutableStateOf<Recording?>(null) }
    var deleteNeedingConsent by remember { mutableStateOf<Uri?>(null) }
    var askOverlay by remember { mutableStateOf(false) }
    // Set while the user is in Android's "Display over other apps" screen.
    var startWhenBack by remember { mutableStateOf(false) }

    LaunchedEffect(reloadKey) {
        recordings = withContext(Dispatchers.IO) { runCatching { Recordings.load(context) }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(Unit) {
        RecorderState.messages.collect { message ->
            reloadKey++
            launch { snackbar.showSnackbar(message) }
        }
    }
    // Reload once a recording has been saved.
    LaunchedEffect(status) { if (status == RecorderStatus.Idle) reloadKey++ }

    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            RecorderService.start(context, result.resultCode, data)
        }
    }
    fun askForScreen() {
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        consentLauncher.launch(manager.createScreenCaptureIntent())
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == false) {
            scope.launch { snackbar.showSnackbar("No microphone permission, so this recording has no sound.") }
        }
        askForScreen()
    }
    fun continueStart() {
        val needed = buildList {
            if (settings.wantsSound && !context.has(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !context.has(Manifest.permission.POST_NOTIFICATIONS)) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isEmpty()) askForScreen() else permissionLauncher.launch(needed.toTypedArray())
    }
    fun startRecording() {
        // Ask for the floating button first, so it doesn't clash with Android's recording prompt.
        if (settings.floatingButton && !Settings.canDrawOverlays(context)) askOverlay = true else continueStart()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        reloadKey++
        if (startWhenBack) {
            startWhenBack = false
            continueStart()
        }
    }

    val deleteConsentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val uri = deleteNeedingConsent
        deleteNeedingConsent = null
        // Android 10 asks for access and the app deletes; from Android 11 the system deletes.
        if (result.resultCode == Activity.RESULT_OK && uri != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            runCatching { Recordings.delete(context, uri) }
        }
        reloadKey++
    }
    fun delete(recording: Recording) {
        try {
            val consent = Recordings.delete(context, recording.uri)
            if (consent != null) {
                deleteNeedingConsent = recording.uri
                deleteConsentLauncher.launch(IntentSenderRequest.Builder(consent).build())
            }
        } catch (e: Exception) {
            scope.launch { snackbar.showSnackbar("Couldn't delete: ${e.message}") }
        }
        reloadKey++
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Screen Recorder") },
                actions = {
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
        ) {
            item {
                RecorderPanel(
                    status = status,
                    summary = settings.summary,
                    onStart = ::startRecording,
                    onPauseToggle = { paused ->
                        RecorderService.send(context, if (paused) RecorderService.ACTION_RESUME else RecorderService.ACTION_PAUSE)
                    },
                    onStop = { RecorderService.send(context, RecorderService.ACTION_STOP) },
                )
            }
            item {
                Text(
                    "Recordings",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                )
            }
            val list = recordings
            when {
                list == null -> Unit
                list.isEmpty() -> item { EmptyRecordings() }
                else -> items(list, key = { it.uri.toString() }) { recording ->
                    RecordingRow(
                        recording = recording,
                        onPlay = { play(context, recording.uri) },
                        onShare = { share(context, recording.uri) },
                        onDelete = { askDelete = recording },
                    )
                    HorizontalDivider(Modifier.padding(start = 88.dp))
                }
            }
        }
    }

    if (askOverlay) {
        AlertDialog(
            onDismissRequest = { askOverlay = false },
            title = { Text("Show the floating button?") },
            text = {
                Text(
                    "To pause and stop from over other apps, Screen Recorder needs " +
                        "“Display over other apps”. Turn it on, then come back and recording starts.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askOverlay = false
                    startWhenBack = true
                    openOverlaySettings(context)
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = { askOverlay = false; continueStart() }) { Text("Record without it") }
            },
        )
    }

    askDelete?.let { recording ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Delete this recording?") },
            text = { Text("${recording.name} will be removed from the phone.") },
            confirmButton = {
                TextButton(onClick = { askDelete = null; delete(recording) }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecorderPanel(
    status: RecorderStatus,
    summary: String,
    onStart: () -> Unit,
    onPauseToggle: (paused: Boolean) -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(vertical = 28.dp, horizontal = 16.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (status) {
                RecorderStatus.Idle -> {
                    RecordButton(onClick = onStart)
                    Spacer(Modifier.height(16.dp))
                    Text("Tap to record the screen", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                RecorderStatus.Starting, RecorderStatus.Saving -> {
                    CircularProgressIndicator(Modifier.size(56.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (status == RecorderStatus.Saving) "Saving…" else "Starting…",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                is RecorderStatus.Recording -> {
                    val elapsed = rememberElapsed(status)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(12.dp).clip(CircleShape)
                                .background(if (status.paused) MaterialTheme.colorScheme.outline else RecordRed),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            formatDuration(elapsed),
                            fontSize = 44.sp,
                            fontWeight = FontWeight.Light,
                        )
                    }
                    Text(
                        if (status.paused) "Paused" else "Recording",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FilledTonalButton(onClick = { onPauseToggle(status.paused) }) {
                            Icon(if (status.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (status.paused) "Resume" else "Pause")
                        }
                        Button(
                            onClick = onStop,
                            colors = ButtonDefaults.buttonColors(containerColor = RecordRed, contentColor = Color.White),
                        ) {
                            Icon(Icons.Filled.Stop, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Stop")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(96.dp)
            .clip(CircleShape)
            .background(RecordRed.copy(alpha = 0.18f))
            .clickable(onClickLabel = "Start recording", role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(RecordRed))
    }
}

@Composable
private fun rememberElapsed(status: RecorderStatus.Recording): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(status) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    return status.elapsedMs(now)
}

@Composable
private fun EmptyRecordings() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.Videocam,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "No recordings yet. They are saved to ${Recordings.FOLDER} and show in your Gallery.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RecordingRow(
    recording: Recording,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val details = buildList {
        if (recording.durationMs > 0) add(formatDuration(recording.durationMs))
        add(Formatter.formatShortFileSize(context, recording.sizeBytes))
    }.joinToString(" · ")
    ListItem(
        modifier = Modifier.clickable(onClickLabel = "Play", onClick = onPlay),
        leadingContent = { Thumbnail(recording.uri) },
        headlineContent = {
            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(recording.addedAtMs)))
        },
        supportingContent = { Text(details) },
        trailingContent = {
            Row {
                IconButton(onClick = onShare) { Icon(Icons.Filled.Share, contentDescription = "Share") }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
            }
        },
    )
}

@Composable
private fun Thumbnail(uri: Uri) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(240, 240), null).asImageBitmap() }.getOrNull()
        }
    }
    Box(
        modifier = Modifier
            .size(width = 56.dp, height = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun Context.has(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

internal fun openOverlaySettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
    runCatching { context.startActivity(intent) }
}

private fun play(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "video/mp4")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No app to play videos", Toast.LENGTH_SHORT).show()
    }
}

private fun share(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("video/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Share recording"))
}
