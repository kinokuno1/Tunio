package ch.tunio.app.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import ch.tunio.app.engine.OfflineVideos
import ch.tunio.app.engine.VideoMode
import ch.tunio.app.player.PlayerController
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The Videos tab: music videos saved on this phone, to watch offline. */
@Composable
fun VideosScreen() {
    val context = LocalContext.current
    val videos by OfflineVideos.videos.collectAsState()
    var deleting by remember { mutableStateOf<OfflineVideos.Video?>(null) }
    val scope = rememberCoroutineScope()
    // Refresh now, then every 2 s while something is still downloading.
    LaunchedEffect(Unit) {
        while (true) {
            OfflineVideos.refresh(context)
            delay(if (OfflineVideos.videos.value.any { !it.done && !it.failed }) 2000 else 10000)
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = LocalBottomInset.current + 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            NavBar()
            LargeTitle("Videos")
        }
        if (videos.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.VideoLibrary, null, tint = Muted, modifier = Modifier.size(48.dp))
                    Spacer(Modifier.height(14.dp))
                    Text("No videos yet", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Tap ⋯ on a song and choose “Download video”. It shows up here, ready to watch without internet.",
                        color = Muted, fontSize = 14.sp, lineHeight = 20.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
        items(videos, key = { it.id }) { v -> VideoCard(v, onPlay = { OfflineVideos.position = 0; OfflineVideos.playing.value = v }, onDelete = { deleting = v }) }
    }
    deleting?.let { v ->
        GlassDialog(
            title = "Delete this video?",
            onDismiss = { deleting = null },
            confirm = {
                TextButton(onClick = { deleting = null; scope.launch { OfflineVideos.delete(context, v) } }) {
                    Text("Delete", color = ErrorText, fontWeight = FontWeight.Bold)
                }
            },
        ) { Text("“${v.title}” will be removed from this phone.") }
    }
}

@Composable
private fun VideoCard(v: OfflineVideos.Video, onPlay: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp))
                .background(Surface30)
                .tap(enabled = v.done) { onPlay() },
            contentAlignment = Alignment.Center,
        ) {
            if (v.thumbnail != null) {
                AsyncImage(v.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (v.done) 0.18f else 0.5f)))
            when {
                v.done -> Box(
                    Modifier.size(56.dp).clip(CircleShape).background(Color.White),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.PlayArrow, "Play", tint = Color.Black, modifier = Modifier.size(34.dp)) }
                v.failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ErrorOutline, null, tint = ErrorText)
                    Spacer(Modifier.width(6.dp))
                    Text("Download failed", color = ErrorText, fontWeight = FontWeight.SemiBold)
                }
                else -> Column(Modifier.padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Downloading… ${(v.progress * 100).toInt()}%", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { v.progress }, color = TextPrimary, trackColor = Color.White.copy(alpha = 0.2f),
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    )
                }
            }
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(v.title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(v.artist.takeIf { it.isNotBlank() }, v.bytes.takeIf { it > 0 }?.let { "%.0f MB".format(it / 1_048_576.0) })
                if (sub.isNotEmpty()) Text(sub.joinToString(" · "), color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(
                Icons.Rounded.DeleteOutline, "Delete", tint = Muted,
                modifier = Modifier.size(40.dp).clip(CircleShape).tap { onDelete() }.padding(8.dp),
            )
        }
    }
}

/** Full-screen player for an offline video. Music pauses; it follows the phone's rotation setting, plus a rotate button. */
@Composable
fun VideoPlayerOverlay() {
    val video by OfflineVideos.playing.collectAsState()
    val v = video ?: return
    val uri = v.uri
    if (uri == null) { // the file is gone: go back to the list instead of showing an empty screen
        LaunchedEffect(v.id) { OfflineVideos.playing.value = null }
        return
    }
    val context = LocalContext.current
    val view = LocalView.current
    val player = remember(v.id) {
        ExoPlayer.Builder(context).build().apply {
            val lang = VideoMode.subs.value
            if (lang.isNotEmpty()) { // subtitles were asked for when downloading: show them
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setPreferredTextLanguage(if (lang == "auto") java.util.Locale.getDefault().language else lang)
                    .setSelectUndeterminedTextLanguage(true)
                    .build()
            }
            setMediaItem(MediaItem.fromUri(uri))
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    ch.tunio.app.engine.VideoMode.messages.tryEmit("Couldn't play this video: ${error.errorCodeName}")
                    OfflineVideos.playing.value = null
                }
            })
            prepare()
            seekTo(OfflineVideos.position)
            playWhenReady = true
        }
    }
    LaunchedEffect(v.id) { if (PlayerController.isPlaying.value) PlayerController.togglePlay() }
    DisposableEffect(player) {
        val activity = context as? Activity
        val window = activity?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            player.release()
            bars?.show(WindowInsetsCompat.Type.systemBars())
            // Back to however the phone was (the rotate button only changes it while the video plays).
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    val close = { OfflineVideos.playing.value = null; OfflineVideos.position = 0 }
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    BackHandler { close() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    this.player = player
                    setShowSubtitleButton(true)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    keepScreenOn = true
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp).align(Alignment.TopStart), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Rounded.Close, "Close", tint = Color.White,
                modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).tap { close() }.padding(10.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(v.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            // Turns the video sideways (or back) by hand: the phone's rotation lock is respected otherwise.
            Icon(
                Icons.Rounded.ScreenRotation, if (landscape) "Portrait" else "Landscape", tint = Color.White,
                modifier = Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).tap {
                    (context as? Activity)?.requestedOrientation =
                        if (landscape) ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
                }.padding(10.dp),
            )
        }
    }
}
