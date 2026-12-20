package com.jedi.ytaudio

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Bg get() = Skins.current.bg
private val Panel get() = Skins.current.panel
private val Line get() = Skins.current.line
private val Sub get() = Skins.current.sub
private val Accent get() = Skins.current.accent
private val TextC get() = Skins.current.text

class MainActivity : ComponentActivity() {
    private val snackbar = SnackbarHostState()
    private lateinit var state: AppState
    private var future: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state = AppState(lifecycleScope, snackbar)
        if (savedInstanceState == null) state.home.start() // 처음 화면: 홈에 등록한 목록
        val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            state.audioPermission = hasAudioPermission(this)
            Downloads.rescan()
        }
        state.audioPermission = hasAudioPermission(this)
        state.requestAudioPermission = { permLauncher.launch(arrayOf(audioPermissionName())) }
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (!state.audioPermission) add(audioPermissionName())
        }
        if (wanted.isNotEmpty()) permLauncher.launch(wanted.toTypedArray())
        Downloads.rescan() // 앱이 직접 만든 파일은 권한 없이도 찾을 수 있다
        handleIntent(intent)
        setContent {
            MyMyTheme {
                // 라이트 스킨이면 상태 바·내비게이션 바 아이콘을 어둡게
                val light = Skins.current.light
                SideEffect {
                    androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run {
                        isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light
                    }
                    window.decorView.setBackgroundColor(Skins.current.bg.toArgb())
                }
                AppScreen(state, snackbar)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            i.getStringExtra(Intent.EXTRA_TEXT)?.let { state.onShared(it) }
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        future = f
        f.addListener({ runCatching { state.attach(f.get()) } }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        state.detach()
        future?.let { MediaController.releaseFuture(it) }
        future = null
        super.onStop()
    }
}

fun audioPermissionName() =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

fun hasAudioPermission(ctx: android.content.Context) =
    ContextCompat.checkSelfPermission(ctx, audioPermissionName()) == android.content.pm.PackageManager.PERMISSION_GRANTED

@Composable
fun MyMyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Skins.current.let { k ->
            val base = if (k.light) lightColorScheme() else darkColorScheme()
            base.copy(
                primary = k.accent, onPrimary = k.onAccent, background = k.bg, onBackground = k.text, surface = k.bg,
                surfaceVariant = k.panel, onSurface = k.text, onSurfaceVariant = k.sub,
                surfaceContainer = k.panel, surfaceContainerHigh = k.panel, surfaceContainerHighest = k.panel,
                surfaceContainerLow = k.panel, outline = k.line, outlineVariant = k.line,
                // 선택된 칩 등(기본 보라색 대신 스킨 색)
                secondaryContainer = k.selected, onSecondaryContainer = k.accent,
            )
        },
        content = content,
    )
}

// ───────────────────────── 상태 ─────────────────────────
class AppState(private val scope: CoroutineScope, private val snackbar: SnackbarHostState) {
    /** 재생기(실제 앱: 서비스에 붙은 MediaController, 테스트: ExoPlayer) */
    var controller by mutableStateOf<Player?>(null)
    var speed by mutableFloatStateOf(1f)
    var showNowPlaying by mutableStateOf(false)
    var query by mutableStateOf("")
    var loading by mutableStateOf(false)
    var results by mutableStateOf(listOf<Track>())
    var resultsTitle by mutableStateOf("")
    var message by mutableStateOf<String?>("커버곡이나 노래를 검색해 보세요.\n유튜브 앱에서 '공유 → MyMy'를 눌러도 됩니다.")
    /** 홈 목록이 있으면 홈부터 */
    var tab by mutableIntStateOf(if (Feeds.list.isEmpty()) Tabs.SEARCH else Tabs.HOME)
    val home = HomeState(scope, this)
    /** 지금 검색 결과가 어디서 왔나(검색어 또는 채널·재생목록 링크) → '홈에 추가' */
    var resultsSource by mutableStateOf<String?>(null)
    /** 마지막으로 저장한 가사 파일 위치(확인용) */
    var lastLyricsSave by mutableStateOf<String?>(null)

    var queue by mutableStateOf(listOf<Track>())
    var index by mutableIntStateOf(-1)
    var isPlaying by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var shuffle by mutableStateOf(false)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)

    var lists by mutableStateOf(Store.loadLists())
    var openList by mutableStateOf<String?>(null)
    var addTarget by mutableStateOf<List<Track>?>(null)    // '재생목록에 추가' 대화상자(한 곡 또는 여러 곡)
    var editing by mutableStateOf<Downloads.Saved?>(null)     // 구간 편집 화면
    var showSettings by mutableStateOf(false)
    var showEq by mutableStateOf(false)
    /** 다른 설치본이 만든 음악 파일까지 읽을 권한 */
    var audioPermission by mutableStateOf(true)
    var requestAudioPermission: () -> Unit = {}

    private var pendingShare: String? = null
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sync()
    }

    val current get() = queue.getOrNull(index)

    fun attach(c: Player) {
        controller = c
        c.addListener(listener)
        sync()
        pendingShare?.let { pendingShare = null; onShared(it) }
    }

    fun detach() {
        controller?.removeListener(listener)
        controller = null
    }

    fun sync() {
        val c = controller ?: return
        queue = (0 until c.mediaItemCount).map { Track.fromMediaItem(c.getMediaItemAt(it)) }
        index = if (c.mediaItemCount == 0) -1 else c.currentMediaItemIndex
        isPlaying = c.isPlaying
        buffering = c.playbackState == Player.STATE_BUFFERING
        shuffle = c.shuffleModeEnabled
        repeat = c.repeatMode
        position = c.currentPosition
        speed = c.playbackParameters.speed
        val d = c.duration
        duration = if (d != C.TIME_UNSET && d > 0) d else (current?.duration ?: 0L) * 1000
    }

    fun toast(text: String) { scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } }

    // ── 검색 ──
    // ── 검색 (스크롤하면 다음 페이지를 이어서 가져옴) ──
    /** 테스트에서 바꿔 끼울 수 있게 분리 */
    var searcher: (String) -> ResultPage = { YouTube.search(it) }
    var resolver: (String) -> Pair<String, List<Track>> = { YouTube.resolve(it) }
    var io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO

    private var nextPage: (() -> ResultPage)? = null
    var hasMore by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var moreError by mutableStateOf<String?>(null)
    /** 검색할 때마다 증가 → 이전 검색의 늦게 도착한 페이지가 섞이지 않게, 목록도 맨 위로 */
    var searchGen by mutableIntStateOf(0)

    private fun setPaging(next: (() -> ResultPage)?) {
        nextPage = next; hasMore = next != null; moreError = null; loadingMore = false
    }

    fun submit() {
        val q = query.trim()
        if (q.isEmpty()) return
        val gen = ++searchGen
        tab = 0; loading = true; message = null; results = emptyList(); setPaging(null)
        val feed = Feeds.parse(q)
        resultsSource = if (feed != null) q else null
        scope.launch {
            runCatching {
                withContext(io) {
                    val url = YouTube.findUrl(q)
                    // 채널 링크: 그 채널의 최신 곡(홈에 추가 가능)
                    if (feed != null && feed.kind == FeedSource.Kind.CHANNEL) Feeds.loader(feed).let { p -> Triple(p.title, p.tracks, p.more) }
                    else if (url != null) resolver(url).let { (t, l) -> Triple(t, l, null) }
                    else searcher(q).let { p -> Triple(q, p.tracks.distinctBy { it.id }, p.more) }
                }
            }.onSuccess { (title, list, more) ->
                if (gen != searchGen) return@onSuccess
                resultsTitle = title; results = list; setPaging(more)
                if (list.isEmpty()) message = "결과가 없습니다."
            }.onFailure { if (gen == searchGen) message = "불러오기 실패: ${it.message}" }
            if (gen == searchGen) loading = false
        }
    }

    /** 다음 페이지 불러오기(목록 끝 근처에 오면 자동 호출) */
    fun loadMore() {
        val next = nextPage ?: return
        if (loadingMore || loading) return
        val gen = searchGen
        loadingMore = true; moreError = null
        scope.launch {
            runCatching { withContext(io) { next() } }
                .onSuccess { p ->
                    if (gen != searchGen) return@onSuccess
                    val seen = results.mapTo(HashSet()) { it.id }
                    results = results + p.tracks.filter { seen.add(it.id) } // 중복 제거
                    nextPage = p.more; hasMore = p.more != null
                }
                .onFailure { if (gen == searchGen) moreError = "더 불러오기 실패: ${it.message}" }
            if (gen == searchGen) loadingMore = false
        }
    }

    fun onShared(text: String) {
        val url = YouTube.findUrl(text) ?: return toast("유튜브 링크가 아닙니다")
        // 채널 링크를 공유하면 홈 목록에 추가
        if (FeedSource.classify(url)?.first == FeedSource.Kind.CHANNEL) { home.add(url); return }
        if (controller == null) { pendingShare = text; return }
        toast("불러오는 중…")
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { YouTube.resolve(url) } }
                .onSuccess { (title, list) ->
                    when {
                        list.isEmpty() -> toast("곡이 없습니다")
                        list.size == 1 -> playNow(list[0])
                        else -> { searchGen++; setPaging(null); results = list; resultsTitle = title; tab = 0; resultsSource = url; setQueue(list, 0) }
                    }
                }.onFailure { toast("실패: ${it.message}") }
        }
    }

    // ── 재생 제어 ──
    private fun go(c: Player) {
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun playNow(t: Track) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) c.setMediaItem(t.toMediaItem())
        else {
            val at = c.currentMediaItemIndex + 1
            c.addMediaItem(at, t.toMediaItem())
            c.seekTo(at, 0)
        }
        go(c)
    }

    fun setQueue(list: List<Track>, start: Int) {
        val c = controller ?: return
        if (list.isEmpty()) return toast("곡이 없습니다")
        c.setMediaItems(list.map { it.toMediaItem() }, start, 0)
        go(c)
    }

    fun enqueue(list: List<Track>) {
        val c = controller ?: return
        val wasEmpty = c.mediaItemCount == 0
        c.addMediaItems(list.map { it.toMediaItem() })
        if (wasEmpty) go(c)
        toast("대기열에 ${list.size}곡 추가")
    }

    fun playNext(t: Track) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return playNow(t)
        c.addMediaItem(c.currentMediaItemIndex + 1, t.toMediaItem())
        toast("다음 곡으로 넣었습니다")
    }

    fun playAt(i: Int) { controller?.let { it.seekTo(i, 0); go(it) } }
    fun removeAt(i: Int) { controller?.removeMediaItem(i) }
    fun moveUp(i: Int) { if (i > 0) controller?.moveMediaItem(i, i - 1) }
    fun clearQueue() { controller?.run { stop(); clearMediaItems() } }
    fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return toast("먼저 곡을 검색해 주세요")
        if (c.isPlaying) c.pause() else go(c)
    }
    fun next() { controller?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() else toast("대기열 끝") } }
    fun prev() { controller?.seekToPrevious() }
    fun seek(ms: Long) { controller?.seekTo(ms); position = ms }
    /** 앞뒤로 건너뛰기(곡 범위 안에서) */
    fun seekBy(deltaMs: Long) {
        val c = controller ?: return
        val d = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: Long.MAX_VALUE
        seek((c.currentPosition + deltaMs).coerceIn(0, (d - 500).coerceAtLeast(0)))
    }
    fun changeSpeed(f: Float) {
        controller?.setPlaybackSpeed(f); speed = f
        toast(if (f == 1f) "보통 속도" else "${f}배속")
    }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; toast(if (it.shuffleModeEnabled) "셔플 켬" else "셔플 끔") } }
    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        toast(mapOf(Player.REPEAT_MODE_OFF to "반복 끔", Player.REPEAT_MODE_ALL to "전체 반복", Player.REPEAT_MODE_ONE to "한 곡 반복")[c.repeatMode]!!)
    }

    // ── 저장(오프라인) ──
    fun download(tracks: List<Track>) {
        val n = Downloads.enqueue(tracks)
        toast(if (n == 0) "이미 저장됐거나 저장 중입니다" else "${n}곡 저장을 시작합니다")
    }
    fun deleteSaved(t: Track) { Downloads.delete(t.id); toast("저장된 파일을 지웠습니다") }

    // ── 플레이리스트 ──
    private fun commit(m: LinkedHashMap<String, List<Track>>) { lists = m; Store.saveLists(m) }
    private fun copy() = LinkedHashMap(lists)

    fun isFav(id: String) = lists[Store.FAVORITES].orEmpty().any { it.id == id }
    fun toggleFav(t: Track) {
        val m = copy()
        val f = m[Store.FAVORITES].orEmpty()
        m[Store.FAVORITES] = if (f.any { it.id == t.id }) f.filter { it.id != t.id }.also { toast("즐겨찾기에서 뺐습니다") }
        else (f + t).also { toast("즐겨찾기에 추가") }
        commit(m)
    }
    /** 재생목록에 곡 추가(이미 있는 곡은 건너뜀). 새 이름이면 목록을 만든다. 추가한 곡 수를 돌려준다 */
    fun addTracks(name: String, tracks: List<Track>): Int {
        val m = copy()
        val cur = m[name].orEmpty()
        val add = tracks.filter { t -> cur.none { it.id == t.id } }.distinctBy { it.id }
        m[name] = cur + add
        commit(m)
        toast(when {
            tracks.isEmpty() -> "'$name' 재생목록을 만들었습니다"
            add.isEmpty() -> "이미 '$name'에 들어 있습니다"
            else -> "'$name'에 ${add.size}곡 추가했습니다"
        })
        return add.size
    }
    fun askAdd(tracks: List<Track>) {
        if (tracks.isEmpty()) return toast("추가할 곡이 없습니다")
        addTarget = tracks
    }
    fun removeFromList(name: String, i: Int) { val m = copy(); m[name] = m[name].orEmpty().filterIndexed { j, _ -> j != i }; commit(m) }
    fun deleteList(name: String) {
        if (name == Store.FAVORITES) return toast("즐겨찾기는 삭제할 수 없습니다")
        val m = copy(); m.remove(name); commit(m); openList = null
    }
}

// ───────────────────────── 화면 ─────────────────────────
fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = s % 3600 / 60; val x = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, x) else "%d:%02d".format(m, x)
}

@Composable
fun AppScreen(s: AppState, snackbar: SnackbarHostState) {
    // 재생 위치 갱신: 플레이어가 연결돼 있을 때만 돈다
    // 재생 중일 때만 위치 갱신(가사 동기화를 위해 0.25초 간격)
    LaunchedEffect(s.controller, s.isPlaying) {
        val c = s.controller ?: return@LaunchedEffect
        if (!s.isPlaying) return@LaunchedEffect
        while (true) { s.position = c.currentPosition; delay(250) }
    }
    LaunchedEffect(Unit) { Downloads.events.collect { s.toast(it) } }
    BackHandler(enabled = s.openList != null) { s.openList = null }

    Scaffold(
        containerColor = Bg,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { PlayerBar(s) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            SearchBox(s)
            // 짧은 이름의 고정 탭: 작은 화면·큰 글씨에서도 네 개가 모두 보이게(곡 수는 각 화면 위에 표시)
            // 탭 5개: 기본 Tab은 좌우 여백(16dp)이 커서 작은 폰·큰 글씨에서 잘리므로 여백을 줄인 탭 줄
            Row(Modifier.fillMaxWidth().background(Bg).selectableGroup()) {
                Tabs.ORDER.forEach { i ->
                    val sel = s.tab == i
                    Column(
                        Modifier.weight(1f).heightIn(min = 46.dp)
                            .selectable(selected = sel, onClick = { s.tab = i }, role = androidx.compose.ui.semantics.Role.Tab)
                            .testTag("tab$i"),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom,
                    ) {
                        Text(Tabs.title(i), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, fontSize = 14.sp,
                            color = if (sel) Accent else Sub, modifier = Modifier.padding(horizontal = 2.dp, vertical = 10.dp))
                        Box(Modifier.fillMaxWidth().height(3.dp).background(if (sel) Accent else Color.Transparent))
                    }
                }
            }
            HorizontalDivider(color = Line)
            when (s.tab) {
                Tabs.HOME -> HomeView(s)
                0 -> ResultsView(s)
                1 -> QueueView(s)
                2 -> ListsView(s)
                else -> SavedView(s)
            }
        }
    }
    AddToListDialog(s)
    s.editing?.let { item -> EditorDialog(s, item) { s.editing = null } }
    if (s.showSettings) SettingsDialog { s.showSettings = false }
    if (s.showEq) EqDialog({ s.showEq = false }, s::toast)
    if (s.showNowPlaying && s.current != null) NowPlayingScreen(s) { s.showNowPlaying = false }
}

@Composable
fun SearchBox(s: AppState) {
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth().padding(12.dp, 10.dp, 4.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = s.query, onValueChange = { s.query = it },
            modifier = Modifier.weight(1f).height(56.dp).testTag("searchField"), singleLine = true,
            textStyle = LocalTextStyle.current.copy(fontSize = 15.sp),
            placeholder = { Text("노래 검색 · URL", color = Sub, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); s.submit() }),
            trailingIcon = { if (s.query.isNotEmpty()) IconButton(onClick = { s.query = "" }) { Icon(Icons.Filled.Close, "지우기") } },
        )
        Spacer(Modifier.width(8.dp))
        FilledIconButton(onClick = { focus.clearFocus(); s.submit() }, modifier = Modifier.size(56.dp).testTag("searchButton"), shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.Filled.Search, "검색")
        }
        IconButton(onClick = { s.showEq = true }, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Filled.GraphicEq, "음향 효과", tint = if (AudioFx.state.enabled) Accent else Sub)
        }
        IconButton(onClick = { s.showSettings = true }, modifier = Modifier.size(40.dp)) { Icon(Icons.Filled.Settings, "설정", tint = Sub) }
    }
}

val TAB_TITLES = Tabs.ORDER.map { Tabs.title(it) }

/** 화면 위 정보 줄 + 버튼들(폭이 모자라면 다음 줄로 넘어감) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HeaderBar(info: String, chips: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(4.dp, 0.dp, 4.dp, 8.dp)) {
        Text(info, color = Sub, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 6.dp))
        FlowRow(Modifier.fillMaxWidth().testTag("headerChips"),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
    }
}

@Composable
fun Chip(text: String, onClick: () -> Unit) {
    // 높이를 고정하지 않고 최소 높이만 둔다 → 큰 글씨에서도 글자 위아래가 잘리지 않음
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(12.dp, 4.dp), modifier = Modifier.heightIn(min = 34.dp)) {
        Text(text, fontSize = 13.sp)
    }
}

@Composable
fun TrackRow(t: Track, highlight: Boolean = false, onClick: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (highlight) Skins.current.highlight else Color.Transparent)
            .clickable(onClick = onClick).padding(8.dp, 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (t.isLocalOnly) Box(Modifier.size(72.dp, 40.dp).clip(RoundedCornerShape(6.dp)).background(Panel), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.MusicNote, null, tint = Sub)
        } else AsyncImage(model = t.thumb, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(72.dp, 40.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text((if (highlight) "♪ " else "") + t.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, lineHeight = 18.sp)
            Text(t.channel + if (t.duration > 0) " · " + fmt(t.duration * 1000) else "", maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = Sub)
        }
        actions()
    }
}

@Composable
fun SmallIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, tint: Color = Sub, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) { Icon(icon, desc, tint = tint, modifier = Modifier.size(20.dp)) }
}

@Composable
fun ResultsView(s: AppState) {
    when {
        s.loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Accent) }
        s.results.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
            Text(s.message ?: "", color = Sub, fontSize = 14.sp)
        }
        else -> key(s.searchGen) { ResultsList(s) }
    }
}

@Composable
fun ResultsList(s: AppState) {
    val listState = rememberLazyListState()
    // 끝에서 5개 이내로 내려오면 다음 페이지 요청
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 5
        }.collect { nearEnd -> if (nearEnd && s.hasMore && s.moreError == null) s.loadMore() }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("resultsList"), state = listState, contentPadding = PaddingValues(8.dp)) {
            item {
                HeaderBar("${s.resultsTitle.ifEmpty { "검색 결과" }} · ${s.results.size}곡" + if (s.hasMore) "+" else "") {
                    Chip("전체 재생") { s.setQueue(s.results, 0) }
                    Chip("대기열에 추가") { s.enqueue(s.results) }
                    Chip("재생목록에 추가") { s.askAdd(s.results) }
                    Chip("모두 저장") { s.download(s.results) }
                    s.resultsSource?.let { src -> if (Feeds.parse(src) != null) Chip("홈에 추가") { s.home.add(src) } }
                }
            }
            itemsIndexed(s.results, key = { i, t -> "$i-${t.id}" }) { _, t ->
                TrackRow(t, onClick = { s.playNow(t) }) {
                    SmallIcon(Icons.Filled.Add, "대기열에 추가") { s.enqueue(listOf(t)) }
                    val fav = s.isFav(t.id)
                    SmallIcon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "즐겨찾기", if (fav) Accent else Sub) { s.toggleFav(t) }
                    DownloadButton(t, s)
                    TrackMenu(t, s)
                }
            }
            item(key = "footer") { ResultsFooter(s) }
        }
}

@Composable
fun ResultsFooter(s: AppState) {
    Box(Modifier.fillMaxWidth().padding(16.dp).testTag("resultsFooter"), contentAlignment = Alignment.Center) {
        when {
            s.loadingMore -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("더 불러오는 중…", color = Sub, fontSize = 13.sp)
            }
            s.moreError != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(s.moreError!!, color = Sub, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Chip("다시 시도") { s.loadMore() }
            }
            s.hasMore -> Chip("결과 더 보기") { s.loadMore() }
            else -> Text("마지막 결과입니다", color = Sub, fontSize = 12.sp)
        }
    }
}

@Composable
fun QueueView(s: AppState) {
    if (s.queue.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { Text("대기열이 비어 있습니다.", color = Sub) }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
        item {
            HeaderBar("대기열 · ${s.queue.size}곡 · ${fmt(s.queue.sumOf { it.duration } * 1000)}") {
                Chip("재생목록에 추가") { s.askAdd(s.queue) }
                Chip("모두 저장") { s.download(s.queue) }
                Chip("비우기") { s.clearQueue() }
            }
        }
        itemsIndexed(s.queue, key = { i, t -> "$i-${t.id}" }) { i, t ->
            TrackRow(t, highlight = i == s.index, onClick = { s.playAt(i) }) {
                DownloadButton(t, s)
                SmallIcon(Icons.Filled.Close, "대기열에서 제거") { s.removeAt(i) }
                TrackMenu(t, s, queueOps = false, extra = listOfNotNull(
                    if (i > 0) MenuAction("위로 이동", Icons.Filled.KeyboardArrowUp) { s.moveUp(i) } else null,
                ))
            }
        }
    }
}

@Composable
fun ListsView(s: AppState) {
    val name = s.openList
    if (name == null) {
        var creating by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
            s.lists.forEach { (n, ts) ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(10.dp)).background(Panel)
                    .clickable { s.openList = n }.padding(14.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(n, fontWeight = FontWeight.SemiBold)
                        Text("${ts.size}곡 · ${fmt(ts.sumOf { it.duration } * 1000)}", color = Sub, fontSize = 12.sp)
                    }
                    IconButton(onClick = { s.setQueue(ts, 0) }) { Icon(Icons.Filled.PlayArrow, "재생", tint = Accent) }
                }
            }
            Chip("새 재생목록") { creating = true }
        }
        if (creating) NameDialog("새 재생목록", "", onDismiss = { creating = false }) { n ->
            creating = false
            if (n !in s.lists) s.addTracks(n, emptyList())
        }
        return
    }
    val tracks = s.lists[name].orEmpty()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { s.openList = null }) { Icon(Icons.Filled.ArrowBack, "뒤로") }
                Text(name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            HeaderBar("${tracks.size}곡 · ${fmt(tracks.sumOf { it.duration } * 1000)}") {
                Chip("재생") { s.setQueue(tracks, 0) }
                Chip("셔플 재생") { s.setQueue(tracks.shuffled(), 0) }
                Chip("모두 저장") { s.download(tracks) }
                if (name != Store.FAVORITES) Chip("삭제") { s.deleteList(name) }
            }
        }
        itemsIndexed(tracks, key = { i, t -> "$i-${t.id}" }) { i, t ->
            TrackRow(t, onClick = { s.setQueue(tracks, i) }) {
                DownloadButton(t, s)
                SmallIcon(Icons.Filled.Close, "이 목록에서 빼기") { s.removeFromList(name, i) }
                TrackMenu(t, s)
            }
        }
    }
}

@Composable
fun DownloadButton(t: Track, s: AppState) {
    val p = Downloads.progress[t.id]
    when {
        Downloads.saved.containsKey(t.id) ->
            SmallIcon(Icons.Filled.DownloadDone, "저장됨", Accent) { s.toast("저장된 곡입니다 (오프라인 재생)") }
        p != null -> Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            if (p < 0f) CircularProgressIndicator(Modifier.size(18.dp), color = Sub, strokeWidth = 2.dp)
            else CircularProgressIndicator(progress = { p }, modifier = Modifier.size(20.dp), color = Accent, strokeWidth = 2.5.dp, trackColor = Line)
        }
        else -> SmallIcon(Icons.Filled.Download, "휴대폰에 저장") { s.download(listOf(t)) }
    }
}

data class MenuAction(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val onClick: () -> Unit)

/** 곡 ⋮ 메뉴: 어느 화면에서든 같은 위치에서 재생목록 추가·즐겨찾기 등을 할 수 있게 */
@Composable
fun TrackMenu(t: Track, s: AppState, queueOps: Boolean = true, extra: List<MenuAction> = emptyList()) {
    var open by remember { mutableStateOf(false) }
    val fav = s.isFav(t.id)
    val items = buildList {
        if (queueOps) {
            add(MenuAction("다음에 재생", Icons.Filled.QueuePlayNext) { s.playNext(t) })
            add(MenuAction("대기열에 추가", Icons.Filled.Add) { s.enqueue(listOf(t)) })
        }
        add(MenuAction("재생목록에 추가", Icons.Filled.PlaylistAdd) { s.askAdd(listOf(t)) })
        add(MenuAction(if (fav) "즐겨찾기 해제" else "즐겨찾기 추가", if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder) { s.toggleFav(t) })
        Downloads.saved[t.id]?.let { saved ->
            if (extra.none { it.label == "구간 편집" }) add(MenuAction("구간 편집(잘라서 저장)", Icons.Filled.ContentCut) { s.editing = saved })
        }
        addAll(extra)
    }
    Box {
        SmallIcon(Icons.Filled.MoreVert, "더보기") { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { m ->
                DropdownMenuItem(text = { Text(m.label) }, leadingIcon = { Icon(m.icon, null) },
                    modifier = Modifier.testTag("menu_${m.label}"),
                    onClick = { open = false; m.onClick() })
            }
        }
    }
}

@Composable
fun SavedView(s: AppState) {
    val items = Downloads.saved.values.sortedByDescending { it.savedAt }
    val active = Downloads.progress.size
    val where = "저장 위치: " + Storage.describe(Storage.get(Storage.Kind.DOWNLOAD)) +
        "\n편집본: " + Storage.describe(Storage.get(Storage.Kind.EDIT))
    if (items.isEmpty() && active == 0) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("저장된 곡이 없습니다.\n곡 옆의 저장(아래 화살표) 버튼을 누르면 휴대폰에 저장되고,\n데이터 없이 재생할 수 있습니다.", color = Sub, fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            Chip(if (Downloads.scanning) "찾는 중…" else "휴대폰 폴더에서 찾기") { Downloads.rescan(announce = true) }
            if (!s.audioPermission) PermissionBanner(s)
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = { s.showSettings = true }) { Text("$where\n(눌러서 변경)", color = Sub, fontSize = 12.sp) }
        }
        return
    }
    val tracks = items.map { it.track }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
        item {
            val mb = items.sumOf { it.size } / 1024.0 / 1024.0
            HeaderBar("저장됨 · ${items.size}곡 · %.1fMB".format(mb) + if (active > 0) " · ${active}곡 저장 중" else "") {
                Chip("전체 재생") { s.setQueue(tracks, 0) }
                Chip("셔플 재생") { s.setQueue(tracks.shuffled(), 0) }
                Chip("재생목록에 추가") { s.askAdd(tracks) }
                Chip(if (Downloads.scanning) "찾는 중…" else "폴더에서 다시 찾기") { Downloads.rescan(announce = true) }
            }
            if (!s.audioPermission) PermissionBanner(s)
            Text(where + "  · 변경", color = Sub, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().clickable { s.showSettings = true }.padding(4.dp, 0.dp, 4.dp, 8.dp))
        }
        itemsIndexed(items, key = { _, it -> it.track.id }) { i, it ->
            var confirm by remember { mutableStateOf(false) }
            TrackRow(it.track, onClick = { s.setQueue(tracks, i) }) {
                SmallIcon(Icons.Filled.Add, "대기열에 추가") { s.enqueue(listOf(it.track)) }
                SmallIcon(Icons.Filled.ContentCut, "구간 편집") { s.editing = it }
                TrackMenu(it.track, s, extra = listOf(MenuAction("파일 삭제", Icons.Filled.Delete) { confirm = true }))
            }
            if (confirm) AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("저장된 파일 삭제") },
                text = { Text("'${it.track.title}' 파일을 휴대폰에서 지울까요?") },
                confirmButton = { TextButton(onClick = { confirm = false; s.deleteSaved(it.track) }) { Text("삭제") } },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("취소") } },
            )
        }
    }
}

/** 재생 중인 곡의 오디오 언어(원본·자동 더빙) 선택 */
@Composable
fun LanguageChip(videoId: String) {
    val choices = AudioLang.choices[videoId] ?: return
    if (choices.size <= 1) return
    val cur = choices.firstOrNull { it.trackId == AudioLang.chosen[videoId] } ?: choices.first()
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.padding(start = 6.dp).clip(RoundedCornerShape(6.dp)).background(Line).testTag("langChip")
            .clickable { open = true }.padding(6.dp, 1.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Translate, null, tint = Accent, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(3.dp))
            Text(cur.label, color = TextC, fontSize = 11.sp, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text("오디오 언어", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(16.dp, 4.dp))
            choices.forEach { c ->
                DropdownMenuItem(
                    text = { Text(c.label + if (c.trackId == cur.trackId) "  ✓" else "") },
                    modifier = Modifier.testTag("lang_${c.trackId}"),
                    onClick = { open = false; if (c.trackId != cur.trackId) AudioLang.choose(videoId, c.trackId) },
                )
            }
        }
    }
}

/** 재설치 전 곡 등 다른 설치본이 만든 파일을 찾으려면 음악 파일 권한이 필요 */
@Composable
fun PermissionBanner(s: AppState) {
    Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 4.dp, 8.dp).clip(RoundedCornerShape(10.dp)).background(Panel).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("앱을 다시 설치하기 전에 저장한 곡도 찾으려면 '음악 및 오디오' 접근 권한이 필요합니다", color = Sub, fontSize = 12.sp,
            modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Chip("권한 허용") { s.requestAudioPermission() }
    }
}

@Composable
fun PlayerBar(s: AppState) {
    val t = s.current
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    Surface(color = Skins.current.player, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(14.dp, 10.dp, 14.dp, 6.dp)) {
            Row(Modifier.testTag("miniPlayer").clickable(enabled = t != null) { s.showNowPlaying = true },
                verticalAlignment = Alignment.CenterVertically) {
                if (t?.isLocalOnly == true) Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(Panel), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.MusicNote, null, tint = Sub)
                } else AsyncImage(model = t?.thumbHq, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(Panel))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(t?.title ?: "재생 중인 곡 없음", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t?.channel ?: "", color = Sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        // 자동 더빙 등 언어 트랙이 여러 개인 곡: 지금 언어 표시 + 바꾸기(저장된 파일은 언어가 정해져 있으므로 제외)
                        if (t != null && !Downloads.isSaved(t.id)) LanguageChip(t.videoId)
                    }
                }
                if (t != null) {
                    val saved = Downloads.saved[t.id]
                    if (saved != null) SmallIcon(Icons.Filled.ContentCut, "구간 편집", Accent) { s.editing = saved }
                    else DownloadButton(t, s)
                    SmallIcon(Icons.Filled.PlaylistAdd, "재생목록에 추가") { s.askAdd(listOf(t)) }
                    val fav = s.isFav(t.id)
                    IconButton(onClick = { s.toggleFav(t) }) {
                        Icon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "즐겨찾기", tint = if (fav) Accent else Sub)
                    }
                }
            }
            val dur = s.duration.coerceAtLeast(1)
            SeekSlider(
                value = if (dragging) dragValue else (s.position.toFloat() / dur).coerceIn(0f, 1f),
                enabled = t != null,
                onValueChange = { dragging = true; dragValue = it },
                onValueChangeFinished = { s.seek((dragValue * dur).toLong()); dragging = false },
            )
            Row(Modifier.fillMaxWidth()) {
                Text(fmt(if (dragging) (dragValue * dur).toLong() else s.position), color = Sub, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                Text(fmt(s.duration), color = Sub, fontSize = 11.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = s::toggleShuffle) { Icon(Icons.Filled.Shuffle, "셔플", tint = if (s.shuffle) Accent else Sub) }
                IconButton(onClick = s::prev) { Icon(Icons.Filled.SkipPrevious, "이전", modifier = Modifier.size(30.dp)) }
                Box(Modifier.size(56.dp).clip(CircleShape).background(TextC).clickable(onClick = s::togglePlay),
                    contentAlignment = Alignment.Center) {
                    if (s.buffering) CircularProgressIndicator(Modifier.size(26.dp), color = Bg, strokeWidth = 3.dp)
                    else Icon(if (s.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, "재생", tint = Bg, modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = s::next) { Icon(Icons.Filled.SkipNext, "다음", modifier = Modifier.size(30.dp)) }
                IconButton(onClick = s::cycleRepeat) {
                    Icon(if (s.repeat == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "반복",
                        tint = if (s.repeat != Player.REPEAT_MODE_OFF) Accent else Sub)
                }
            }
        }
    }
}

/** 얇은 트랙 + 동그란 손잡이 슬라이더 (Material3 기본의 막대 손잡이·끝점 표시 제거) */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeekSlider(value: Float, enabled: Boolean, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit) {
    val colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Line,
        disabledThumbColor = Line, disabledActiveTrackColor = Line, disabledInactiveTrackColor = Line)
    Slider(
        value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
        enabled = enabled, colors = colors, modifier = Modifier.fillMaxWidth().height(28.dp).testTag("seekSlider"),
        thumb = { Box(Modifier.size(14.dp).clip(CircleShape).background(if (enabled) Accent else Line)) },
        track = { st ->
            SliderDefaults.Track(sliderState = st, modifier = Modifier.height(4.dp), enabled = enabled, colors = colors,
                drawStopIndicator = null, thumbTrackGapSize = 0.dp, trackInsideCornerSize = 2.dp)
        },
    )
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    CenterDialog(onDismiss = onDismiss, tag = "nameDialog") {
        Column(Modifier.padding(20.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("재생목록 이름") },
                modifier = Modifier.fillMaxWidth().testTag("nameField"))
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("취소") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { onOk(text.trim()) }, enabled = text.isNotBlank(), modifier = Modifier.testTag("nameOk")) { Text("확인") }
            }
        }
    }
}


@Composable
fun AddToListDialog(s: AppState) {
    val tracks = s.addTarget ?: return
    var creating by remember(tracks) { mutableStateOf(false) }
    var newName by remember(tracks) { mutableStateOf("") }
    val close = { s.addTarget = null }
    CenterDialog(onDismiss = close, tag = "addToListDialog") {
            Column(Modifier.padding(20.dp)) {
                Text("재생목록에 추가", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(if (tracks.size == 1) tracks[0].title else "${tracks.size}곡", color = Sub, fontSize = 13.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    s.lists.forEach { (n, ts) ->
                        val have = tracks.count { t -> ts.any { it.id == t.id } }
                        val all = have == tracks.size
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).testTag("addToList_$n")
                                .clickable(enabled = !all) { s.addTracks(n, tracks); close() }.padding(10.dp, 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (n == Store.FAVORITES) Icons.Filled.Favorite else Icons.Filled.QueueMusic, null, tint = Accent)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(n, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${ts.size}곡", color = Sub, fontSize = 12.sp)
                            }
                            Text(when { all -> "추가됨"; have > 0 -> "${tracks.size - have}곡 추가"; else -> "추가" },
                                color = if (all) Sub else Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                HorizontalDivider(color = Line, modifier = Modifier.padding(vertical = 8.dp))
                if (!creating) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).testTag("newListButton")
                            .clickable { creating = true }.padding(10.dp, 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Add, null, tint = Accent)
                        Spacer(Modifier.width(12.dp))
                        Text("새 재생목록 만들기", color = Accent, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    OutlinedTextField(newName, { newName = it }, singleLine = true, label = { Text("새 재생목록 이름") },
                        modifier = Modifier.fillMaxWidth().testTag("newListField"))
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { creating = false; newName = "" }) { Text("취소") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { s.addTracks(newName.trim(), tracks); close() }, enabled = newName.isNotBlank(),
                            modifier = Modifier.testTag("newListCreate")) { Text("만들고 추가") }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = close) { Text("닫기") }
                }
            }
    }
}

/**
 * 가운데 카드형 대화상자. 창은 화면 전체 크기로 고정하고(내용에 따라 창 크기가 바뀌지 않음)
 * 바깥 어두운 영역을 누르면 닫힌다.
 */
@Composable
fun CenterDialog(onDismiss: () -> Unit, tag: String, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier.fillMaxSize().clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null, onClick = onDismiss,
            ).safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp), color = Panel,
                modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp).padding(24.dp).testTag(tag)
                    .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null) {}, // 카드 안쪽 누름은 닫지 않음
            ) { content() }
        }
    }
}
