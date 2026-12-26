package ch.tunio.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.tunio.app.engine.AudioStore
import ch.tunio.app.engine.OfflineVideos
import ch.tunio.app.engine.VideoMode
import kotlinx.coroutines.delay

/** One step of a transfer: what's happening, and how far (null = no percentage yet). */
private data class TransferStep(
    val icon: ImageVector, val title: String, val label: String, val progress: Float?, val phase: String,
    val cancel: () -> Unit = {},
)

/** Songs being downloaded right now (offline downloads), as a step. */
@Composable
private fun songStep(): TransferStep? {
    val q by AudioStore.queue.collectAsState()
    val progress by AudioStore.progress.collectAsState()
    if (q.pending <= 0) return null
    val p = q.currentId?.let { progress[it] }
    val count = if (q.total > 1) "  ·  ${q.done + q.failed + 1} of ${q.total}" else ""
    return if (p == null || p < 0f) {
        // TransferStep 1: the home server (or the phone) finds the song and gets it ready.
        TransferStep(Icons.Rounded.MusicNote, q.current ?: "Song", "Getting the song ready$count", null, "making:${q.currentId}", { AudioStore.cancelAll() })
    } else {
        // TransferStep 2: the phone downloads it.
        TransferStep(Icons.Rounded.MusicNote, q.current ?: "Song", "Downloading ${(p * 100).toInt()}%$count", p, "download:${q.currentId}", { AudioStore.cancelAll() })
    }
}

/** The video being made by the home server, then downloaded by the phone, as a step. */
@Composable
private fun videoStep(): TransferStep? {
    val making by VideoMode.making.collectAsState()
    val videos by OfflineVideos.videos.collectAsState()
    making?.let { m ->
        return TransferStep(
            Icons.Rounded.Movie, m.title,
            if (m.waiting) "Making the video…" else "Making the video ${(m.progress * 100).toInt()}%",
            if (m.waiting) null else m.progress, "making:${m.title}", { VideoMode.cancel() },
        )
    }
    val d = videos.firstOrNull { !it.done && !it.failed } ?: return null
    return TransferStep(Icons.Rounded.Movie, d.title, "Downloading the video ${(d.progress * 100).toInt()}%", d.progress, "download:${d.id}", { VideoMode.cancel() })
}

/** Whether the transfer panel shows anything (for the space the floating bars take). */
@Composable
fun transferRows(): Int {
    val undo by ch.tunio.app.engine.Undo.pending.collectAsState()
    return listOfNotNull(songStep(), videoStep()).size + (if (undo != null) 1 else 0)
}

/**
 * Two separate progress bars, one for songs and one for videos. Each shows step 1 (the song or video being made
 * ready) and then starts again from 0 for step 2 (the phone downloading it).
 */
@Composable
fun TransferBars() {
    val context = LocalContext.current
    val song = songStep()
    val video = videoStep()
    val making by VideoMode.making.collectAsState()
    // Video downloads are done by Android's downloader: ask it how far along they are while a video is on its way.
    LaunchedEffect(Unit) {
        while (true) {
            if (VideoMode.making.value != null || OfflineVideos.videos.value.any { !it.done && !it.failed }) OfflineVideos.refresh(context)
            delay(1000)
        }
    }
    LaunchedEffect(making) { if (making == null) OfflineVideos.refresh(context) } // step 1 just ended: pick up step 2
    val undo by ch.tunio.app.engine.Undo.pending.collectAsState()
    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
        AnimatedVisibility(undo != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            undo?.let { UndoRow(it) }
        }
        AnimatedVisibility(song != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            song?.let { TransferRow(it) }
        }
        AnimatedVisibility(video != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            video?.let { TransferRow(it) }
        }
    }
}

@Composable
private fun TransferRow(step: TransferStep) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .padding(bottom = 8.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(MenuBg)
            .border(1.dp, Glass.rim, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(step.icon, null, tint = TextPrimary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(step.title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(step.label, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(
                Icons.Rounded.Close, "Cancel", tint = Muted,
                modifier = Modifier.size(36.dp).clip(androidx.compose.foundation.shape.CircleShape).tap { step.cancel() }.padding(8.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        // A new step starts a fresh bar from 0 (keyed on the step), then it glides to each new value.
        val bar = remember(step.phase) { Animatable(0f) }
        LaunchedEffect(step.phase, step.progress) { step.progress?.let { bar.animateTo(it, tween(400)) } }
        if (step.progress == null) {
            LinearProgressIndicator(
                color = TextPrimary, trackColor = Color.White.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
            )
        } else {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.14f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(bar.value.coerceIn(0f, 1f)).background(TextPrimary))
            }
        }
    }
}

/** "Deleted “X” · Undo", with a bar that shrinks until the delete becomes permanent. */
@Composable
private fun UndoRow(p: ch.tunio.app.engine.Undo.Pending) {
    val shape = RoundedCornerShape(16.dp)
    // Time left, from when it was deleted (so it stays right if the screen redraws).
    val left = remember(p) { Animatable(1f - ((System.currentTimeMillis() - p.started) / (ch.tunio.app.engine.Undo.SECONDS * 1000f)).coerceIn(0f, 1f)) }
    LaunchedEffect(p) {
        left.animateTo(0f, tween((left.value * ch.tunio.app.engine.Undo.SECONDS * 1000).toInt(), easing = androidx.compose.animation.core.LinearEasing))
    }
    Column(
        Modifier
            .padding(bottom = 8.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(MenuBg)
            .border(1.dp, Glass.rim, shape)
            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Delete, null, tint = TextPrimary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(p.message, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            Text(
                "Undo", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).tap { ch.tunio.app.engine.Undo.undo() }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.padding(end = 8.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.14f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(left.value).background(TextPrimary))
        }
    }
}
