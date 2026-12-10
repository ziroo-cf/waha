package com.waha.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.waha.data.PlayerPreferencesStore
import com.waha.data.SavedVideosStore
import com.waha.data.WatchHistoryStore
import com.waha.domain.PlaybackResolver
import com.waha.domain.VideoItem
import com.waha.domain.VideoSuggestionsEngine
import com.waha.domain.WahaPlayer
import com.waha.domain.displayThumbnailUrl
import com.waha.domain.formatPlaybackTime
import com.waha.domain.toMediaSource
import com.waha.ui.theme.WahaCardBg
import com.waha.ui.theme.WahaCardBg2
import com.waha.ui.theme.WahaDarkBg
import com.waha.ui.theme.WahaLine
import com.waha.ui.theme.WahaOrangeText
import com.waha.ui.theme.WahaTeal
import com.waha.ui.theme.WahaTealBright
import com.waha.ui.theme.WahaTextMuted
import com.waha.ui.theme.WahaTextWarm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.media3.session.MediaSession

/** Playback speeds offered in the player's settings sheet. */
private val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/** Video heights offered in the player's settings sheet; null means "best available". */
private val QUALITY_OPTIONS = listOf<Int?>(null, 360, 480, 720, 1080)

/** Arabic label for a playback-speed option. */
private fun speedLabel(speed: Float): String = when (speed) {
    0.5f -> "0.5×"
    0.75f -> "0.75×"
    1f -> "عادي"
    1.25f -> "1.25×"
    1.5f -> "1.5×"
    2f -> "2×"
    else -> "${speed}×"
}

/** Arabic label for a video-quality option; null means "auto". */
private fun qualityLabel(height: Int?): String = if (height == null) "تلقائي" else "${height}p"

/** How the current video is being played. */
private sealed interface PlaybackState {
    data object Loading : PlaybackState

    /** A direct stream URL (on-device extraction or Piped), played natively by ExoPlayer. */
    data object Native : PlaybackState

    /** No playable source could be resolved for the video. */
    data class Error(val message: String, val videoId: String?) : PlaybackState
}

private fun Activity.enterImmersiveFullscreen() {
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    WindowCompat.getInsetsController(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

private fun Activity.exitImmersiveFullscreen() {
    // Restore the system's own orientation decision (auto-rotate) instead of
    // locking to portrait, so leaving the player never strands the app sideways.
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoPlayerModal(
    video: VideoItem,
    allVideos: List<VideoItem>,
    onVideoSelect: (VideoItem) -> Unit,
    onClose: () -> Unit,
    /** Where playback starts — the Continue Watching row passes the saved position. */
    startPositionMs: Long = 0L
) {
    val context = LocalContext.current
    val activity = context as? Activity

    val isSaved by SavedVideosStore.rememberSavedState(video.id)
    // derivedStateOf so a saved playback position (which only moves the position
    // maps) does not invalidate this whole player: only a changed watched set does.
    val watchedIds by remember { derivedStateOf { WatchHistoryStore.watchedIds } }
    // Ranking thousands of titles takes long enough to drop frames, so it runs off
    // the main thread and the rail fills in as soon as the result is ready.
    val suggestions by produceState(emptyList(), video.id, allVideos, watchedIds) {
        value = withContext(Dispatchers.Default) {
            VideoSuggestionsEngine.build(video, allVideos, watchedIds)
        }
    }
    val listState = rememberLazyGridState()
    val columns = rememberWahaWindowInfo().gridColumns

    var isFullscreen by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var isScrubbing by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableStateOf(1f) }
    // The chosen quality belongs to the viewer, so it starts from (and is saved
    // to) the shared preference instead of resetting on every open.
    var qualityHeight by remember { mutableStateOf(PlayerPreferencesStore.qualityHeight.value) }
    var playback by remember(video.id) { mutableStateOf<PlaybackState>(PlaybackState.Loading) }
    // False until the first frame is on screen. The surface is black before that, so
    // the video's own thumbnail stands in for the picture.
    var firstFrameRendered by remember(video.id) { mutableStateOf(false) }
    var retryKey by remember { mutableStateOf(0) }

    // New player states: buffering, ended, double-tap feedback, resume position.
    var isBuffering by remember { mutableStateOf(false) }
    var isEnded by remember { mutableStateOf(false) }
    var seekFeedback by remember { mutableStateOf<Int?>(null) } // -1 = back, +1 = forward
    var resumeFrom by remember { mutableLongStateOf(0L) }

    val player = remember(context) { WahaPlayer.create(context) }
    val currentVideo by rememberUpdatedState(video)

    /**
     * Remembers where [videoId] stopped. Called on pause and when the player
     * leaves the screen, which is what the Continue Watching list resumes from.
     */
    fun saveProgress(videoId: String) {
        runCatching {
            WatchHistoryStore.updateProgress(
                videoId = videoId,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                totalDurationMs = player.duration.coerceAtLeast(0L)
            )
        }
    }

    DisposableEffect(context, player) {
        val mediaSession = MediaSession.Builder(context, player).build()

        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                // Remember the spot on every pause, not just on close: the app
                // can be killed from the background at any moment.
                if (!playing) saveProgress(currentVideo.id)
            }

            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = state == Player.STATE_BUFFERING
                isEnded = state == Player.STATE_ENDED
            }

            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
            }

            override fun onPlayerError(error: PlaybackException) {
                playback = PlaybackState.Error("تعذّر تشغيل الفيديو", PlaybackResolver.extractYouTubeId(currentVideo))
            }
        }
        player.addListener(listener)

        onDispose {
            player.removeListener(listener)
            activity?.exitImmersiveFullscreen()
            mediaSession.release()
            player.stop()
            player.clearMediaItems()
            player.release()
        }
    }

    // Registered after the player (so it forgets first): the last known position
    // is still readable when this runs. This is what Continue Watching picks up.
    DisposableEffect(video.id) {
        onDispose { saveProgress(video.id) }
    }

    LaunchedEffect(video.id) {
        resumeFrom = startPositionMs.coerceAtLeast(0L)
        listState.scrollToItem(0)
        showSettings = false
        controlsVisible = true
    }

    // Hide the double-tap seek icon shortly after it appears.
    LaunchedEffect(seekFeedback) {
        if (seekFeedback != null) {
            delay(600)
            seekFeedback = null
        }
    }

    // Resolve a playable stream whenever the video, retry, or quality changes.
    LaunchedEffect(video.id, retryKey, qualityHeight) {
        playback = PlaybackState.Loading
        firstFrameRendered = false
        player.stop()
        player.clearMediaItems()

        val youtubeId = PlaybackResolver.extractYouTubeId(video)
        if (youtubeId == null) {
            playback = PlaybackState.Error("تعذّر تحديد معرّف الفيديو", null)
            return@LaunchedEffect
        }

        // On-device extraction first, public Piped instances as the fallback.
        val source = PlaybackResolver.resolve(video, maxHeight = qualityHeight)
        if (source != null) {
            player.setMediaSource(source.toMediaSource(context), resumeFrom)
            resumeFrom = 0L
            player.prepare()
            player.playWhenReady = true
            playback = PlaybackState.Native
        } else {
            playback = PlaybackState.Error("تعذّر تشغيل الفيديو", youtubeId)
        }
    }

    // Keep the player at the chosen speed.
    LaunchedEffect(player, playbackSpeed) { player.setPlaybackSpeed(playbackSpeed) }

    LaunchedEffect(isFullscreen) {
        if (isFullscreen) activity?.enterImmersiveFullscreen() else activity?.exitImmersiveFullscreen()
    }

    LaunchedEffect(controlsVisible, isScrubbing, isPlaying) {
        if (controlsVisible && isPlaying && !isScrubbing) {
            delay(4_000)
            controlsVisible = false
        }
    }

    LaunchedEffect(video.id) { WatchHistoryStore.record(video.id) }

    BackHandler(enabled = isFullscreen) { isFullscreen = false }

    Box(modifier = Modifier.fillMaxSize().background(WahaDarkBg)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isFullscreen) Modifier else Modifier.statusBarsPadding())
        ) {
            Box(
                modifier = if (isFullscreen) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                }
            ) {
                if (playback is PlaybackState.Native) {
                    PlayerSurface(
                        player = player,
                        modifier = Modifier.fillMaxSize()
                    )

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(Modifier.fillMaxSize()) {
                            listOf(-1, 1).forEach { dir ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .pointerInput(Unit) {
                                            detectTapGestures(
                                                onTap = { controlsVisible = !controlsVisible },
                                                onDoubleTap = {
                                                    val target = player.currentPosition + dir * 10_000L
                                                    player.seekTo(
                                                        target.coerceIn(0L, player.duration.coerceAtLeast(0L))
                                                    )
                                                    seekFeedback = dir
                                                }
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    androidx.compose.animation.AnimatedVisibility(
                                        visible = seekFeedback == dir,
                                        enter = fadeIn(),
                                        exit = fadeOut()
                                    ) {
                                        Icon(
                                            imageVector = if (dir < 0) Icons.Filled.Replay10 else Icons.Filled.Forward10,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier
                                                .size(56.dp)
                                                .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                                                .padding(10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    PlayerControls(
                        player = player,
                        isFullscreen = isFullscreen,
                        isPlaying = isPlaying,
                        visible = controlsVisible,
                        onToggleFullscreen = { isFullscreen = !isFullscreen },
                        onOpenSettings = { showSettings = true },
                        onScrubbingChange = { isScrubbing = it },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )

                    if (isBuffering) {
                        CircularProgressIndicator(
                            color = WahaTealBright,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = controlsVisible && !isBuffering,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.Center)
                    ) {
                        IconButton(
                            onClick = {
                                when {
                                    isPlaying -> player.pause()
                                    else -> {
                                        if (isEnded) player.seekTo(0)
                                        player.play()
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(64.dp)
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                        ) {
                            Icon(
                                imageVector = when {
                                    isEnded -> Icons.Filled.Replay
                                    isPlaying -> Icons.Filled.Pause
                                    else -> Icons.Filled.PlayArrow
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }

                    if (isFullscreen) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = controlsVisible,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.align(Alignment.TopStart)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)
                                        )
                                    )
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { isFullscreen = false }) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "رجوع",
                                        tint = Color.White
                                    )
                                }
                                Text(
                                    video.title,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // The stream has to resolve and the decoder warm up before the first
                // frame arrives, and the surface is black until then. The video's own
                // thumbnail fills it, with the loading circle over the picture.
                if (playback !is PlaybackState.Error && !firstFrameRendered) {
                    AsyncImage(
                        model = video.displayThumbnailUrl(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black)
                    )
                    // A light scrim keeps the circle readable over a bright picture.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.35f))
                    )
                    CircularProgressIndicator(
                        color = WahaTeal,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                when (val state = playback) {
                    is PlaybackState.Error -> Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(state.message, color = WahaTextWarm)
                        Row {
                            TextButton(onClick = { retryKey++ }) {
                                Text("إعادة المحاولة", color = WahaOrangeText)
                            }
                        }
                    }

                    else -> Unit
                }
            }

            if (!isFullscreen) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (columns > 1) 8.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = WahaTextWarm)
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 4.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = video.title,
                                        color = WahaTextWarm,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (video.meta.isNotBlank()) {
                                        Text(
                                            text = video.meta,
                                            color = WahaTextMuted,
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { SavedVideosStore.toggle(video.id) },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                        contentDescription = if (isSaved) "إزالة من المحفوظات" else "إضافة للمحفوظات",
                                        tint = if (isSaved) MaterialTheme.colorScheme.secondary else WahaTextMuted
                                    )
                                }
                            }

                            HorizontalDivider(color = WahaLine, thickness = 1.dp)
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = "شاهد المزيد",
                            color = WahaTextWarm,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(suggestions, key = { it.id }) { suggestion ->
                        VideoCard(video = suggestion, onClick = { onVideoSelect(suggestion) })
                    }
                }
            }
        }
    }

    if (showSettings) {
        PlaybackSettingsSheet(
            playbackSpeed = playbackSpeed,
            qualityHeight = qualityHeight,
            onSpeedSelect = { playbackSpeed = it },
            onQualitySelect = {
                if (it != qualityHeight) resumeFrom = player.currentPosition
                qualityHeight = it
                PlayerPreferencesStore.setQualityHeight(it)
                showSettings = false
            },
            onDismiss = { showSettings = false }
        )
    }
}

/** Bottom sheet exposing playback speed and preferred video quality. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackSettingsSheet(
    playbackSpeed: Float,
    qualityHeight: Int?,
    onSpeedSelect: (Float) -> Unit,
    onQualitySelect: (Int?) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = WahaCardBg,
        contentColor = WahaTextWarm
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "إعدادات التشغيل",
                color = WahaTextWarm,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
            Text("سرعة التشغيل", color = WahaTextMuted, fontSize = 13.sp)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PLAYBACK_SPEEDS.forEach { speed ->
                    FilterChip(
                        selected = playbackSpeed == speed,
                        onClick = { onSpeedSelect(speed) },
                        label = { Text(speedLabel(speed)) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = WahaCardBg2,
                            labelColor = WahaTextWarm,
                            selectedContainerColor = WahaTeal,
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }
            Text("الجودة", color = WahaTextMuted, fontSize = 13.sp)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QUALITY_OPTIONS.forEach { height ->
                    FilterChip(
                        selected = qualityHeight == height,
                        onClick = { onQualitySelect(height) },
                        label = { Text(qualityLabel(height)) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = WahaCardBg2,
                            labelColor = WahaTextWarm,
                            selectedContainerColor = WahaTeal,
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }
        }
    }
}

/** A compact, colourful control bar laid over the video, YouTube-style. */
@Composable
private fun PlayerControls(
    player: ExoPlayer,
    isFullscreen: Boolean,
    isPlaying: Boolean,
    visible: Boolean,
    onToggleFullscreen: () -> Unit,
    onOpenSettings: () -> Unit,
    onScrubbingChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var scrubPosition by remember { mutableStateOf<Float?>(null) }

    // Poll the player so the seek bar advances without a recomposition storm.
    LaunchedEffect(player) {
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            val reported = player.duration
            durationMs = if (reported > 0L) reported else 0L
            delay(250)
        }
    }

    val hasDuration = durationMs > 0L
    val sliderValue = (scrubPosition ?: positionMs.toFloat())
        .coerceIn(0f, durationMs.toFloat().coerceAtLeast(1f))

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                    )
                )
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Text(formatPlaybackTime(sliderValue.toLong()), color = Color.White, fontSize = 11.sp)

            Slider(
                value = sliderValue,
                onValueChange = {
                    scrubPosition = it
                    onScrubbingChange(true)
                },
                onValueChangeFinished = {
                    scrubPosition?.let { player.seekTo(it.toLong()) }
                    scrubPosition = null
                    onScrubbingChange(false)
                },
                valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
                enabled = hasDuration,
                colors = SliderDefaults.colors(
                    thumbColor = WahaTealBright,
                    activeTrackColor = WahaTealBright,
                    inactiveTrackColor = Color.White.copy(alpha = 0.30f)
                ),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
            )

            Text(formatPlaybackTime(durationMs), color = Color.White, fontSize = 11.sp)

            IconButton(onClick = onOpenSettings, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = "إعدادات التشغيل",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }

            IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                    contentDescription = if (isFullscreen) "إنهاء ملء الشاشة" else "ملء الشاشة",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }}
    }
}

/** Hosts the native ExoPlayer surface. */
@Composable
private fun PlayerSurface(player: ExoPlayer, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                // The screen draws its own colourful controls over the surface.
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setBackgroundColor(android.graphics.Color.BLACK)
                setShutterBackgroundColor(android.graphics.Color.BLACK)
            }
        },
        update = { view ->
            view.player = player
            view.keepScreenOn = true
        },
        modifier = modifier.background(Color.Black)
    )
}