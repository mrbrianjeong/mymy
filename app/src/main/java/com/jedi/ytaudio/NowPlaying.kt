package com.jedi.ytaudio

import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.Player
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val K get() = Skins.current

/** 앨범 아트에서 배경색 뽑기(Palette) */
private suspend fun albumColor(ctx: android.content.Context, url: String, light: Boolean): Color? = withContext(Dispatchers.IO) {
    runCatching {
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url).allowHardware(false).size(96).build())
        val bmp = ((r as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@runCatching null
        val p = Palette.from(bmp).generate()
        val argb = if (light) p.getLightMutedColor(p.getDominantColor(0)) else p.getDarkVibrantColor(p.getDarkMutedColor(p.getDominantColor(0)))
        if (argb == 0) null else Color(argb)
    }.getOrNull()
}

/** 전체 화면 재생기 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(s: AppState, onClose: () -> Unit) {
    val t = s.current ?: return
    val ctx = LocalContext.current
    var page by rememberSaveable { mutableIntStateOf(0) } // 0 앨범, 1 가사, 2 대기열
    var tint by remember(t.id) { mutableStateOf<Color?>(null) }
    LaunchedEffect(t.id, Skins.albumTint, K.light) {
        tint = if (Skins.albumTint && !t.isLocalOnly) albumColor(ctx, t.thumbHq, K.light) else null
    }
    LaunchedEffect(t.id) { LyricsRepo.load(t) }

    // 별도 대화창이 아니라 앱 화면 위에 덮는다: 갤럭시 제스처 바·상태 바 여백(인셋)을 앱과 똑같이 받아
    // 아래 버튼이 내비게이션 바에 가려지지 않는다.
    androidx.activity.compose.BackHandler(onBack = onClose)
    run {
        val top = (tint ?: K.accent).copy(alpha = if (K.light) 0.35f else 0.55f).compositeOver(K.bg)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, K.bg, K.bg)))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } } // 아래 화면으로 터치가 새지 않게
            .testTag("nowPlaying")) {
          // 대화창 안은 테마 글자색이 안 넘어오므로 스킨 글자색을 직접 지정
          androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides K.text) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp).padding(bottom = 8.dp).widthIn(max = 640.dp).align(Alignment.TopCenter)) {
                // 위 줄
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.KeyboardArrowDown, "닫기", Modifier.size(30.dp)) }
                    Text("지금 재생 중", Modifier.weight(1f), color = K.text, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    TrackMenu(t, s, queueOps = false, extra = listOf(
                        MenuAction("음향 효과", Icons.Filled.GraphicEq) { s.showEq = true },
                    ))
                }
                // 앨범 / 가사 / 대기열
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    listOf("앨범", "가사", "대기열").forEachIndexed { i, n ->
                        FilterChip(selected = page == i, onClick = { page = i }, label = { Text(n) }, modifier = Modifier.testTag("np_tab_$i"))
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (page) {
                        0 -> AlbumPage(s, t)
                        1 -> LyricsPage(s, t)
                        else -> QueuePage(s)
                    }
                }
                Controls(s)
            }
          }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumPage(s: AppState, t: Track) {
    val density = LocalDensity.current
    var drag by remember { mutableFloatStateOf(0f) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        // 앨범 자켓: 좌우로 밀면 이전/다음 곡
        Box(
            Modifier.fillMaxWidth(0.86f).aspectRatio(1f).weight(1f, fill = false)
                .graphicsOffset(drag)
                .shadow(16.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp)).background(K.panel)
                .testTag("albumArt")
                .pointerInput(t.id) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val th = with(density) { 80.dp.toPx() }
                            if (drag < -th) s.next() else if (drag > th) s.prev()
                            drag = 0f
                        },
                        onDragCancel = { drag = 0f },
                    ) { _, d -> drag += d }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (t.isLocalOnly) Icon(Icons.Filled.MusicNote, null, tint = K.sub, modifier = Modifier.size(96.dp))
            else {
                // 고화질(1280×720) → 없으면 중간 화질. 둘 다 16:9라 가운데를 정사각형으로 자른다
                var url by remember(t.id) { mutableStateOf("https://i.ytimg.com/vi/${t.videoId}/maxresdefault.jpg") }
                AsyncImage(model = url, contentDescription = "앨범 자켓", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    onError = { if ("maxres" in url) url = t.thumbHq.replace("hqdefault", "mqdefault") })
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.title, color = K.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    modifier = Modifier.basicMarquee().testTag("npTitle"))
                Text(t.channel, color = K.sub, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!Downloads.isSaved(t.id)) LanguageChip(t.videoId)
            }
            IconButton(onClick = { s.askAdd(listOf(t)) }) { Icon(Icons.Filled.PlaylistAdd, "재생목록에 추가", tint = K.sub) }
            val fav = s.isFav(t.id)
            IconButton(onClick = { s.toggleFav(t) }) {
                Icon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "즐겨찾기", tint = if (fav) K.accent else K.sub)
            }
        }
    }
}

private fun Modifier.graphicsOffset(dx: Float) = this.then(Modifier.offset { androidx.compose.ui.unit.IntOffset((dx * 0.4f).toInt(), 0) })

/** 가사: 재생에 맞춰 자동으로 내려가고, 손으로 올리고 내릴 수 있으며, 줄을 누르면 그 위치로 */
@Composable
private fun LyricsPage(s: AppState, t: Track) {
    when (val st = LyricsRepo.states[t.id]) {
        null, LyricsRepo.State.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = K.accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp)); Text("가사를 찾는 중…", color = K.sub)
            }
        }
        is LyricsRepo.State.Ready -> LyricsList(s, t, st)
        else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (st is LyricsRepo.State.Failed) "가사를 불러오지 못했습니다" else "이 곡의 가사를 찾지 못했습니다", color = K.sub)
            LyricsRepo.diag[t.id]?.let { Text(it, color = K.sub, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp, 6.dp).testTag("lyricsDiag")) }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { LyricsRepo.load(t, force = true) }) { Text("다시 찾기") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LyricsList(s: AppState, t: Track, st: LyricsRepo.State.Ready) {
    val ly = st.lyrics
    val ctx = LocalContext.current
    val list = rememberLazyListState()
    val offset = LyricsRepo.offsetOf(t, ly)
    val cur = ly.indexAt(s.position + 250 - offset)
    var userAt by remember { mutableLongStateOf(0L) }       // 마지막으로 손으로 스크롤한 시각
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val follow = ly.synced && now - userAt > 3500
    val nested = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) userAt = System.currentTimeMillis()
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(cur, follow, ly) {
        now = System.currentTimeMillis()
        if (follow && cur >= 0) {
            val vh = list.layoutInfo.viewportSize.height
            list.animateScrollToItem(cur, scrollOffset = -(vh / 3))
        }
    }
    LaunchedEffect(userAt) { if (userAt > 0) { delay(3600); now = System.currentTimeMillis() } }

    Column(Modifier.fillMaxSize()) {
        LyricsHeader(s, t, st, offset)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize().nestedScroll(nested).testTag("lyricsList"), state = list,
                contentPadding = PaddingValues(vertical = 16.dp)) {
                itemsIndexed(ly.lines) { i, line ->
                    val active = i == cur
                    val past = ly.synced && cur >= 0 && i < cur
                    Text(
                        line.text.ifEmpty { " " },
                        color = when { active -> K.accent; past -> K.sub; ly.synced -> K.text.copy(alpha = 0.75f); else -> K.text },
                        fontSize = if (active) 22.sp else 18.sp, lineHeight = if (active) 30.sp else 26.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .testTag(if (active) "lyric_current" else "lyric_$i")
                            .combinedClickable(
                                enabled = line.timeMs != null,
                                onClick = { s.seek((line.timeMs!! + offset).coerceAtLeast(0)); userAt = 0; now = System.currentTimeMillis() },
                                onLongClick = {
                                    // 길게 누르면: 지금 들리는 부분이 이 줄이 되도록 싱크를 맞춘다
                                    LyricsRepo.setOffset(t, ly, s.position - line.timeMs!!)
                                    userAt = 0; now = System.currentTimeMillis()
                                    android.widget.Toast.makeText(ctx, "이 줄에 맞춰 가사 싱크를 조정했어요", android.widget.Toast.LENGTH_SHORT).show()
                                },
                            )
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                    )
                }
            }
            if (ly.synced && !follow) {
                SuggestionChip(onClick = { userAt = 0; now = System.currentTimeMillis() }, label = { Text("현재 가사로") },
                    modifier = Modifier.align(Alignment.BottomCenter).testTag("lyricsFollow"))
            }
        }
    }
}

/** 가사·자막 파일로 저장(TXT/LRC/SRT), 복사, 공유 */
@Composable
private fun LyricsSaveButton(s: AppState, t: Track, ly: Lyrics, offset: Long) {
    var open by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // 저장은 다른 스레드에서 끝날 수 있으므로 알림은 항상 화면 스레드에서
    fun toast(m: String) { android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(ctx, m, android.widget.Toast.LENGTH_LONG).show() } }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("lyricsSave")) {
            Icon(Icons.Filled.Download, "가사·자막 저장", tint = K.sub)
        }
        DropdownMenu(open, { open = false }) {
            Text("'${ly.chip}' 저장", color = K.sub, fontSize = 12.sp, modifier = Modifier.padding(14.dp, 6.dp))
            LyricsExport.formatsFor(ly).forEach { f ->
                DropdownMenuItem(text = { Text(f.label) }, modifier = Modifier.testTag("lysave_${f.name}"),
                    leadingIcon = { Icon(Icons.Filled.Description, null) },
                    onClick = {
                        open = false
                        scope.launch {
                            runCatching { withContext(s.io) { LyricsExport.save(t, ly, offset, f) } }
                                .onSuccess { s.lastLyricsSave = it; toast("저장했어요: $it") }
                                .onFailure { toast("저장 실패: ${it.message}") }
                        }
                    })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("가사 복사") }, modifier = Modifier.testTag("lysave_copy"),
                leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                onClick = {
                    open = false
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm.setPrimaryClip(android.content.ClipData.newPlainText(t.title, LyricsExport.render(t, ly, offset, LyricsExport.Format.TXT)))
                    toast("가사를 복사했어요")
                })
            DropdownMenuItem(text = { Text("공유") }, modifier = Modifier.testTag("lysave_share"),
                leadingIcon = { Icon(Icons.Filled.Share, null) },
                onClick = {
                    open = false
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_SUBJECT, t.title)
                        .putExtra(android.content.Intent.EXTRA_TEXT, LyricsExport.render(t, ly, offset, LyricsExport.Format.TXT))
                    runCatching { ctx.startActivity(android.content.Intent.createChooser(send, "가사 공유").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                })
        }
    }
}

/** 가사 위: 가사·자막 출처를 버튼으로 바로 고르기 + 싱크(빠르게/느리게) */
@Composable
private fun LyricsHeader(s: AppState, t: Track, st: LyricsRepo.State.Ready, offset: Long) {
    val ly = st.lyrics
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f).testTag("lyricsSources"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(st.all) { i, o ->
                    FilterChip(selected = o == ly, onClick = { LyricsRepo.choose(t, o) }, label = { Text(o.chip, fontSize = 12.sp, maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = K.accent.copy(alpha = 0.22f), selectedLabelColor = K.accent),
                        modifier = Modifier.testTag("lysrc_$i"))
                }
            }
            IconButton(onClick = { LyricsRepo.load(t, force = true) }, modifier = Modifier.testTag("lysrc_reload")) {
                Icon(Icons.Filled.Refresh, "가사·자막 다시 찾기", tint = K.sub)
            }
            LyricsSaveButton(s, t, ly, offset)
        }
        if (ly.synced) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("싱크", color = K.sub, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp))
            Spacer(Modifier.weight(1f))
            // 가사가 노래보다 먼저 나오면 '늦게', 늦게 나오면 '빠르게'
            TextButton(onClick = { LyricsRepo.setOffset(t, ly, offset - 500) }, modifier = Modifier.testTag("syncEarlier"),
                contentPadding = PaddingValues(horizontal = 8.dp)) { Text("◀ 빠르게", fontSize = 12.sp) }
            Text(if (offset == 0L) "0.0초" else "%+.1f초".format(offset / 1000.0), color = if (offset == 0L) K.sub else K.accent,
                fontSize = 12.sp, modifier = Modifier.testTag("syncLabel").clickable { LyricsRepo.setOffset(t, ly, 0) }.padding(6.dp))
            TextButton(onClick = { LyricsRepo.setOffset(t, ly, offset + 500) }, modifier = Modifier.testTag("syncLater"),
                contentPadding = PaddingValues(horizontal = 8.dp)) { Text("느리게 ▶", fontSize = 12.sp) }
        }
        val hint = if (ly.synced) "어긋나면 지금 부르는 줄을 길게 누르세요 · 싱크 숫자를 누르면 원래대로" else null
        listOfNotNull(ly.note, hint).forEach {
            Text(it, color = K.sub, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
        }
    }
}

@Composable
private fun QueuePage(s: AppState) {
    LazyColumn(Modifier.fillMaxSize().testTag("npQueue")) {
        itemsIndexed(s.queue) { i, q ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (i == s.index) K.highlight else Color.Transparent)
                .clickable { s.playAt(i) }.padding(10.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", color = K.sub, fontSize = 12.sp, modifier = Modifier.width(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(q.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (i == s.index) FontWeight.Bold else FontWeight.Normal,
                        color = if (i == s.index) K.accent else K.text)
                    Text(q.channel, color = K.sub, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

/** 재생 위치·버튼·속도·타이머 */
@Composable
private fun Controls(s: AppState) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val dur = s.duration.coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        SeekSlider(
            value = if (dragging) dragValue else (s.position.toFloat() / dur).coerceIn(0f, 1f), enabled = true,
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = { s.seek((dragValue * dur).toLong()); dragging = false },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(fmt(if (dragging) (dragValue * dur).toLong() else s.position), color = K.sub, fontSize = 12.sp, modifier = Modifier.testTag("npPos"))
            Spacer(Modifier.weight(1f))
            Text("-" + fmt((s.duration - s.position).coerceAtLeast(0)), color = K.sub, fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = s::toggleShuffle) { Icon(Icons.Filled.Shuffle, "셔플", tint = if (s.shuffle) K.accent else K.sub) }
            HoldButton(Icons.Filled.SkipPrevious, "이전 곡", onTap = s::prev, onHold = { s.seekBy(-3000) })
            IconButton(onClick = { s.seekBy(-10_000) }) { Icon(Icons.Filled.Replay10, "10초 뒤로", Modifier.size(28.dp)) }
            Box(Modifier.size(68.dp).clip(CircleShape).background(K.accent).clickable(onClick = s::togglePlay).testTag("npPlay"),
                contentAlignment = Alignment.Center) {
                if (s.buffering) CircularProgressIndicator(Modifier.size(28.dp), color = K.onAccent, strokeWidth = 3.dp)
                else Icon(if (s.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (s.isPlaying) "일시정지" else "재생",
                    tint = K.onAccent, modifier = Modifier.size(38.dp))
            }
            IconButton(onClick = { s.seekBy(10_000) }) { Icon(Icons.Filled.Forward10, "10초 앞으로", Modifier.size(28.dp)) }
            HoldButton(Icons.Filled.SkipNext, "다음 곡", onTap = s::next, onHold = { s.seekBy(3000) })
            IconButton(onClick = s::cycleRepeat) {
                Icon(if (s.repeat == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "반복",
                    tint = if (s.repeat != Player.REPEAT_MODE_OFF) K.accent else K.sub)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            SpeedChip(s)
            SleepChip()
            AssistChip(onClick = { s.showEq = true }, label = { Text("음향") },
                leadingIcon = { Icon(Icons.Filled.GraphicEq, null, Modifier.size(16.dp), tint = if (AudioFx.state.enabled) K.accent else K.sub) })
        }
    }
}

/** 누르면 onTap, 0.4초 이상 누르고 있으면 손을 뗄 때까지 onHold 반복(빨리 감기/되감기) */
@Composable
fun HoldButton(icon: ImageVector, desc: String, onTap: () -> Unit, onHold: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    val hold by rememberUpdatedState(onHold)
    val scope = rememberCoroutineScope()
    var holding by remember { mutableStateOf(false) }
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(if (holding) K.accent.copy(alpha = 0.2f) else Color.Transparent)
            .semantics { contentDescription = desc; role = Role.Button; onClick(desc) { tap(); true } }
            .testTag("hold_$desc")
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    var held = false
                    val job = scope.launch {
                        delay(400); held = true; holding = true
                        while (true) { hold(); delay(200) }
                    }
                    waitForUpOrCancellation()
                    job.cancel(); holding = false
                    if (!held) tap()
                }
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(34.dp)) }
}

@Composable
private fun SpeedChip(s: AppState) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(onClick = { open = true }, label = { Text(if (s.speed == 1f) "1.0x" else "${s.speed}x") },
            leadingIcon = { Icon(Icons.Filled.Speed, null, Modifier.size(16.dp), tint = if (s.speed != 1f) K.accent else K.sub) },
            modifier = Modifier.testTag("speedChip"))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { f ->
                DropdownMenuItem(text = { Text((if (f == 1f) "1.0x (보통)" else "${f}x") + if (s.speed == f) "  ✓" else "") },
                    modifier = Modifier.testTag("speed_$f"), onClick = { open = false; s.changeSpeed(f) })
            }
        }
    }
}

@Composable
private fun SleepChip() {
    var open by remember { mutableStateOf(false) }
    // 남은 시간 표시를 1초마다 갱신
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(SleepTimer.endAt) { while (SleepTimer.endAt > 0) { delay(1000); tick++ } }
    Box {
        AssistChip(onClick = { open = true }, label = { Text(SleepTimer.label().also { tick }) },
            leadingIcon = { Icon(Icons.Filled.Bedtime, null, Modifier.size(16.dp), tint = if (SleepTimer.active) K.accent else K.sub) },
            modifier = Modifier.testTag("sleepChip"))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(15, 30, 45, 60, 90).forEach { m ->
                DropdownMenuItem(text = { Text("${m}분 뒤 멈춤") }, modifier = Modifier.testTag("sleep_$m"),
                    onClick = { open = false; SleepTimer.start(m) })
            }
            DropdownMenuItem(text = { Text("이 곡이 끝나면 멈춤") }, modifier = Modifier.testTag("sleep_eot"),
                onClick = { open = false; SleepTimer.startEndOfTrack() })
            if (SleepTimer.active) DropdownMenuItem(text = { Text("타이머 끄기") }, modifier = Modifier.testTag("sleep_off"),
                onClick = { open = false; SleepTimer.cancel() })
        }
    }
}
