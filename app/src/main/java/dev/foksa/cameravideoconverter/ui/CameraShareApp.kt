package dev.foksa.cameravideoconverter.ui

import android.graphics.BitmapFactory
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.foksa.cameravideoconverter.CameraShareViewModel
import dev.foksa.cameravideoconverter.R
import dev.foksa.cameravideoconverter.transcoder.ConversionJob
import dev.foksa.cameravideoconverter.transcoder.ExportSpec
import dev.foksa.cameravideoconverter.transcoder.JobState
import dev.foksa.cameravideoconverter.transcoder.estimatedOutputBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraShareApp(
    viewModel: CameraShareViewModel,
    onStartConversions: () -> Unit,
    onCancelConversion: () -> Unit,
    onShare: (Uri) -> Unit,
    onOpen: (Uri) -> Unit,
) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val thumbnailVersions by viewModel.thumbnailVersions.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        viewModel.addVideos(it)
    }
    var showAbout by remember { mutableStateOf(false) }
    val hasQueued = jobs.any { it.state == JobState.QUEUED }
    val isConverting = jobs.any { it.state == JobState.CONVERTING }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Camera Video Converter", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Private, offline video conversion",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (jobs.any { it.state !in setOf(JobState.QUEUED, JobState.CONVERTING, JobState.ANALYZING) }) {
                        IconButton(onClick = viewModel::clearFinished) {
                            Icon(Icons.Default.Delete, "Clear finished")
                        }
                    }
                    IconButton(onClick = { showAbout = true }) {
                        Icon(Icons.Default.Info, "About")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { picker.launch(arrayOf("video/*")) }) {
                Icon(Icons.Default.Add, "Choose videos")
            }
        },
        bottomBar = {
            AnimatedVisibility(hasQueued || isConverting) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (hasQueued) {
                        Button(
                            onClick = onStartConversions,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.PlayArrow, null)
                            Text("Convert queued")
                        }
                    }
                    if (isConverting) {
                        FilledTonalButton(
                            onClick = onCancelConversion,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Cancel, null)
                            Text("Cancel current")
                        }
                    }
                }
            }
        },
    ) { padding ->
        if (jobs.isEmpty()) {
            EmptyState(
                modifier = Modifier.padding(padding),
                choose = { picker.launch(arrayOf("video/*")) },
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 104.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    PresetCard(nativeAvailable = viewModel.nativeDecoderAvailable)
                }
                items(jobs, key = ConversionJob::id) { job ->
                    JobCard(
                        job = job,
                        thumbnailPath = viewModel.thumbnailPath(job.id),
                        thumbnailVersion = thumbnailVersions[job.id] ?: 0L,
                        onShare = onShare,
                        onOpen = onOpen,
                        onRetry = { viewModel.retry(job.id, onStartConversions) },
                        onRemove = { viewModel.remove(job.id) },
                    )
                }
            }
        }
    }

    if (showAbout) {
        AboutDialog(viewModel.nativeDecoderAvailable) { showAbout = false }
    }
}

@Composable
private fun EmptyState(modifier: Modifier, choose: () -> Unit) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Default.VideoFile,
                null,
                modifier = Modifier.size(72.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(20.dp))
            Text("Make camera videos shareable", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "Choose H.264 or H.265 MP4/MOV clips. Conversion stays on this device and creates a standard 1080p H.264 copy.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = choose) {
                Icon(Icons.Default.Add, null)
                Text("Choose videos")
            }
        }
    }
}

@Composable
private fun PresetCard(nativeAvailable: Boolean) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text("1080p Share preset", fontWeight = FontWeight.SemiBold)
            Text(
                "H.264 · 8-bit 4:2:0 · SDR BT.709 · up to 60 fps · AAC stereo",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!nativeAvailable) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "The FFmpegKitNext decoder pack could not be loaded on this device. Hardware-compatible clips can still use the Android media engine.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun JobCard(
    job: ConversionJob,
    thumbnailPath: String,
    thumbnailVersion: Long,
    onShare: (Uri) -> Unit,
    onOpen: (Uri) -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusIcon(job.state)
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        job.displayName,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        statusLabel(job),
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColor(job.state),
                    )
                }
                if (job.state != JobState.CONVERTING && job.state != JobState.ANALYZING) {
                    IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, "Remove") }
                }
            }
            JobThumbnail(
                path = thumbnailPath,
                version = thumbnailVersion,
                contentDescription = "Preview of ${job.displayName}",
            )
            if (job.state == JobState.CONVERTING) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { job.progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("${job.progress}%", style = MaterialTheme.typography.labelSmall)
            }
            job.probe?.let { probe ->
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                val spec = ExportSpec.forProbe(probe)
                MetadataRow("Video", "${probe.codecLabel}, ${probe.profileLabel}")
                MetadataRow(
                    "Source",
                    "${probe.displayWidth}×${probe.displayHeight} · ${formatFps(probe.frameRate)} fps · " +
                        "${probe.bitDepth?.let { "$it-bit" } ?: "bit depth unknown"} · ${probe.chromaSampling.label}",
                )
                MetadataRow("Duration", formatDuration(probe.durationMs))
                MetadataRow("Audio", audioLabel(probe.audioCodec, probe.audioChannels, probe.audioSampleRate))
                if (job.state == JobState.QUEUED) {
                    MetadataRow(
                        "Output",
                        "${spec.width}×${spec.height} · ${formatFps(spec.frameRate)} fps · about ${formatBytes(probe.estimatedOutputBytes(spec))}",
                    )
                }
            }
            job.error?.let { failure ->
                Spacer(Modifier.height(10.dp))
                Text(failure.message, color = MaterialTheme.colorScheme.error)
                failure.technicalDetail?.takeIf(String::isNotBlank)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                }
            }
            JobActions(job, onShare, onOpen, onRetry)
        }
    }
}

@Composable
private fun JobThumbnail(
    path: String,
    version: Long,
    contentDescription: String,
) {
    val thumbnail by produceState<ImageBitmap?>(null, path, version) {
        value = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(path)?.asImageBitmap()
        }
    }
    thumbnail?.let { image ->
        Spacer(Modifier.height(12.dp))
        Image(
            bitmap = image,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
        )
    }
}

@Composable
private fun JobActions(
    job: ConversionJob,
    onShare: (Uri) -> Unit,
    onOpen: (Uri) -> Unit,
    onRetry: () -> Unit,
) {
    val shareUri = when (job.state) {
        JobState.ALREADY_COMPATIBLE -> job.sourceUri
        JobState.COMPLETED -> job.outputUri
        else -> null
    }
    if (shareUri != null || job.state in setOf(JobState.FAILED, JobState.CANCELED, JobState.INTERRUPTED)) {
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shareUri != null) {
                FilledTonalButton(onClick = { onShare(shareUri) }) {
                    Icon(Icons.Default.Share, null)
                    Text(if (job.state == JobState.ALREADY_COMPATIBLE) "Share original" else "Share")
                }
                TextButton(onClick = { onOpen(shareUri) }) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null)
                    Text("Open")
                }
            }
            if (job.state in setOf(JobState.FAILED, JobState.CANCELED, JobState.INTERRUPTED) && job.probe?.rejectionReason == null) {
                TextButton(onClick = onRetry) {
                    Icon(Icons.Default.Refresh, null)
                    Text("Retry")
                }
            }
        }
    }
}

@Composable
private fun StatusIcon(state: JobState) {
    when (state) {
        JobState.ANALYZING -> CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
        JobState.COMPLETED, JobState.ALREADY_COMPATIBLE -> Icon(
            Icons.Default.CheckCircle,
            null,
            tint = Color(0xFF2B8A3E),
        )
        JobState.CONVERTING -> CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 3.dp)
        else -> Icon(Icons.Default.VideoFile, null, tint = statusColor(state))
    }
}

@Composable
private fun MetadataRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, modifier = Modifier.weight(0.25f), style = MaterialTheme.typography.labelMedium)
        Text(value, modifier = Modifier.weight(0.75f), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AboutDialog(nativeAvailable: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var showLicenses by remember { mutableStateOf(false) }
    if (showLicenses) {
        val notices = remember(context) { loadLegalNotices(context) }
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            title = { Text("Open-source licenses") },
            text = {
                Text(
                    notices,
                    modifier = Modifier
                        .heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = { showLicenses = false }) { Text("Back") }
            },
        )
        return
    }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("About Camera Video Converter") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Version 0.1.0")
                Text("Videos never leave your device. The app has no internet permission, advertising, analytics, accounts, or subscriptions.")
                Text(
                    if (nativeAvailable) "FFmpegKitNext 8.1.1 · FFmpeg 8.1.2: available"
                    else "FFmpegKitNext decoder pack could not be loaded on this device",
                )
                Text("Source: github.com/arthenica/ffmpeg-kit-next (v8.1.1)")
                Text("Application source is Apache-2.0. FFmpegKitNext and FFmpeg are LGPL-3.0-or-later. This app is not affiliated with or endorsed by Sony.")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { uriHandler.openUri(PRIVACY_POLICY_URL) }) {
                    Text("Privacy policy")
                }
                TextButton(onClick = { showLicenses = true }) { Text("Open-source licenses") }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

private const val PRIVACY_POLICY_URL =
    "https://foksa.github.io/camera-video-converter/privacy/"

private fun loadLegalNotices(context: Context): String {
    val rawNotices = listOf(
        R.raw.ffmpeg_license to "FFmpegKitNext and FFmpeg — GNU LGPLv3",
        R.raw.cpu_features_license to "cpu_features — Apache License 2.0",
        R.raw.ffmpeg_source_offer to "Corresponding source offer",
    ).map { (id, heading) ->
        val text = context.resources.openRawResource(id).bufferedReader().use { it.readText() }
        "$heading\n\n$text"
    }
    val gpl = context.assets.open("legal/GPL-3.0.txt").bufferedReader().use { it.readText() }
    return (rawNotices + "GNU General Public License v3\n\n$gpl").joinToString("\n\n──────────\n\n")
}

private fun statusLabel(job: ConversionJob): String = when (job.state) {
    JobState.ANALYZING -> "Analyzing…"
    JobState.QUEUED -> "Ready to convert"
    JobState.ALREADY_COMPATIBLE -> "Already compatible — no conversion needed"
    JobState.CONVERTING -> "Converting with offline media engine"
    JobState.COMPLETED -> "Saved to Movies/Camera Video Converter"
    JobState.FAILED -> "Could not convert"
    JobState.CANCELED -> "Canceled"
    JobState.INTERRUPTED -> "Interrupted"
}

@Composable
private fun statusColor(state: JobState): Color = when (state) {
    JobState.COMPLETED, JobState.ALREADY_COMPATIBLE -> Color(0xFF2B8A3E)
    JobState.FAILED -> MaterialTheme.colorScheme.error
    JobState.CANCELED, JobState.INTERRUPTED -> Color(0xFFE67700)
    else -> MaterialTheme.colorScheme.primary
}

private fun formatFps(value: Double): String = if (value <= 0.0) "Unknown" else {
    if (kotlin.math.abs(value - value.toInt()) < 0.01) value.toInt().toString()
    else String.format(Locale.US, "%.2f", value)
}

private fun formatDuration(milliseconds: Long): String {
    if (milliseconds <= 0) return "Unknown"
    val seconds = milliseconds / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "Unknown"
    bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    else -> "%.0f MB".format(bytes / (1024.0 * 1024.0))
}

private fun audioLabel(codec: String?, channels: Int?, sampleRate: Int?): String = when {
    codec == null -> "No audio"
    else -> listOfNotNull(
        codec.substringAfter('/').uppercase(),
        channels?.let { "$it ch" },
        sampleRate?.let { "${it / 1000} kHz" },
    ).joinToString(" · ")
}
