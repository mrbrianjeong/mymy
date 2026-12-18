package com.jedi.ytaudio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Sub get() = Skins.current.sub
private val Accent get() = Skins.current.accent

/** 탭 번호(기존 번호는 그대로 두고 홈을 4번으로 추가, 화면에서는 맨 앞) */
object Tabs {
    const val SEARCH = 0; const val QUEUE = 1; const val LISTS = 2; const val SAVED = 3; const val HOME = 4
    val ORDER = listOf(HOME, SEARCH, QUEUE, LISTS, SAVED)
    fun title(i: Int) = when (i) { HOME -> "홈"; SEARCH -> "검색"; QUEUE -> "대기열"; LISTS -> "목록"; else -> "저장됨" }
}

/** 홈 화면 상태: 고른 목록의 곡들(무한 스크롤), 새 곡 수 */
class HomeState(private val scope: CoroutineScope, private val s: AppState) {
    companion object { const val ALL = "__all__" }
    var selected by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var tracks by mutableStateOf(listOf<Track>())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var hasMore by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var gen by mutableIntStateOf(0)
    var showAdd by mutableStateOf(false)
    val newCounts = mutableStateMapOf<String, Int>()
    private var next: (() -> ResultPage)? = null

    /** 앱 시작: 첫 목록을 바로 보여주고, 나머지는 뒤에서 새 곡 수만 확인 */
    fun start() {
        if (Feeds.list.isEmpty()) return
        open(Feeds.list.first().key)
        scope.launch {
            for (f in Feeds.list.drop(1).toList()) {
                if (Feeds.isFresh(f.key)) { Feeds.cached(f.key)?.let { newCounts[f.key] = Feeds.newCount(Feeds.seenTop(f.key), it.second) }; continue }
                runCatching { withContext(s.io) { Feeds.loader(f) } }.onSuccess { p ->
                    Feeds.updateMeta(f.key, p.title, p.avatar); Feeds.saveCache(f.key, p.tracks)
                    newCounts[f.key] = Feeds.newCount(Feeds.seenTop(f.key), p.tracks)
                }
            }
        }
    }

    fun open(key: String, force: Boolean = false) {
        val g = ++gen
        selected = key; error = null; next = null; hasMore = false; loadingMore = false
        if (key == ALL) return openAll(g)
        val f = Feeds.list.firstOrNull { it.key == key } ?: return
        title = f.title
        val cache = Feeds.cached(key)
        tracks = cache?.second ?: emptyList()
        if (!force && cache != null && Feeds.isFresh(key)) {
            // 저장해 둔 첫 페이지는 새로 고칠 때까지 '더 보기'를 위해 다시 불러와야 함 → 끝에 오면 새로 불러옴
            hasMore = key != ALL; next = null
            finishSeen(key, tracks); return
        }
        loading = tracks.isEmpty()
        scope.launch {
            runCatching { withContext(s.io) { Feeds.loader(f) } }
                .onSuccess { p ->
                    if (g != gen) return@onSuccess
                    Feeds.updateMeta(key, p.title, p.avatar)
                    title = Feeds.list.firstOrNull { it.key == key }?.title ?: p.title
                    tracks = p.tracks; next = p.more; hasMore = p.more != null
                    Feeds.saveCache(key, p.tracks)
                    if (p.tracks.isEmpty()) error = "곡이 없습니다."
                    finishSeen(key, p.tracks)
                }
                .onFailure { if (g == gen) error = "불러오기 실패: ${it.message}" }
            if (g == gen) loading = false
        }
    }

    private fun finishSeen(key: String, list: List<Track>) { Feeds.markSeen(key, list); newCounts.remove(key) }

    private fun openAll(g: Int) {
        title = "모아보기"
        val feeds = Feeds.list.toList()
        tracks = Feeds.interleave(feeds.map { Feeds.cached(it.key)?.second ?: emptyList() })
        loading = tracks.isEmpty()
        scope.launch {
            val pages = feeds.map { f ->
                async { runCatching { withContext(s.io) { Feeds.loader(f) } }.getOrNull()?.also { p ->
                    Feeds.updateMeta(f.key, p.title, p.avatar); Feeds.saveCache(f.key, p.tracks)
                } }
            }.awaitAll()
            if (g != gen) return@launch
            val got = pages.mapIndexed { i, p -> p?.tracks ?: Feeds.cached(feeds[i].key)?.second ?: emptyList() }
            tracks = Feeds.interleave(got)
            if (tracks.isEmpty()) error = "불러오기 실패"
            loading = false
        }
    }

    fun loadMore() {
        val key = selected ?: return
        if (loading || loadingMore || !hasMore) return
        val g = gen
        loadingMore = true
        scope.launch {
            runCatching {
                withContext(s.io) {
                    // 저장본으로 보여주던 중이면 첫 페이지를 다시 받아 '다음 페이지' 고리를 얻는다(화면은 그대로)
                    val n = next ?: Feeds.list.firstOrNull { it.key == key }?.let { f -> Feeds.loader(f).more }
                    n?.invoke()
                }
            }.onSuccess { p ->
                if (g != gen) return@onSuccess
                if (p == null) { hasMore = false; next = null; return@onSuccess }
                val seen = tracks.mapTo(HashSet()) { it.id }
                tracks = tracks + p.tracks.filter { seen.add(it.id) }
                next = p.more; hasMore = p.more != null
            }.onFailure { if (g == gen) { hasMore = false; s.toast("더 불러오기 실패: ${it.message}") } }
            if (g == gen) loadingMore = false
        }
    }

    /** 링크/검색어로 목록 추가 후 바로 열기 */
    fun add(text: String): Boolean {
        val f = Feeds.parse(text) ?: run { s.toast("유튜브 채널·재생목록 링크나 검색어를 넣어 주세요"); return false }
        if (!Feeds.add(f)) { s.toast("이미 있는 목록입니다"); open(f.key); return false }
        s.tab = Tabs.HOME
        open(f.key, force = true)
        s.toast("홈에 '${f.title}' 추가")
        return true
    }

    fun remove(key: String) {
        Feeds.remove(key); newCounts.remove(key)
        if (selected == key) Feeds.list.firstOrNull()?.let { open(it.key) } ?: run { selected = null; tracks = emptyList() }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeView(s: AppState) {
    val h = s.home
    Column(Modifier.fillMaxSize()) {
        // 등록한 목록 줄
      // 목록 줄 + 오른쪽 끝에 항상 보이는 '추가' 버튼
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f).testTag("feedRow"), contentPadding = PaddingValues(10.dp, 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (Feeds.list.size >= 2) item {
                FeedChip("모아보기", null, Icons.Filled.Layers, h.selected == HomeState.ALL, 0, "feed_all", { h.open(HomeState.ALL) }, null)
            }
            itemsIndexed(Feeds.list, key = { _, f -> f.key }) { i, f ->
                var menu by remember { mutableStateOf(false) }
                var rename by remember { mutableStateOf(false) }
                Box {
                    FeedChip(f.title, f.avatar, if (f.kind == FeedSource.Kind.SEARCH) Icons.Filled.Search else Icons.Filled.PlaylistPlay,
                        h.selected == f.key, h.newCounts[f.key] ?: 0, "feed_$i", { h.open(f.key) }, { menu = true })
                    DropdownMenu(menu, { menu = false }) {
                        Text("${f.kindLabel} · ${f.target}", color = Sub, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 260.dp).padding(14.dp, 4.dp))
                        DropdownMenuItem(text = { Text("새로 고침") }, leadingIcon = { Icon(Icons.Filled.Refresh, null) },
                            modifier = Modifier.testTag("menu_새로 고침"), onClick = { menu = false; h.open(f.key, force = true) })
                        if (i > 0) DropdownMenuItem(text = { Text("맨 앞으로") }, leadingIcon = { Icon(Icons.Filled.KeyboardArrowLeft, null) },
                            modifier = Modifier.testTag("menu_맨 앞으로"), onClick = { menu = false; Feeds.moveToFront(f.key) })
                        DropdownMenuItem(text = { Text("이름 바꾸기") }, leadingIcon = { Icon(Icons.Filled.Edit, null) },
                            modifier = Modifier.testTag("menu_이름 바꾸기"), onClick = { menu = false; rename = true })
                        DropdownMenuItem(text = { Text("홈에서 삭제") }, leadingIcon = { Icon(Icons.Filled.Delete, null) },
                            modifier = Modifier.testTag("menu_홈에서 삭제"), onClick = { menu = false; h.remove(f.key) })
                    }
                }
                if (rename) NameDialog("목록 이름 바꾸기", f.title, { rename = false }) { n ->
                    rename = false; Feeds.rename(f.key, n); if (h.selected == f.key) h.title = n
                }
            }
        }
        FilledTonalIconButton(onClick = { h.showAdd = true }, modifier = Modifier.padding(end = 8.dp).size(36.dp).testTag("feedAdd")) {
            Icon(Icons.Filled.Add, "홈에 목록 추가", Modifier.size(20.dp))
        }
      }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                Feeds.list.isEmpty() -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("자주 듣는 유튜브 채널·재생목록 링크나 검색어를 홈에 추가하세요.\n여기서 최신 곡을 바로 고를 수 있습니다.", color = Sub, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp)); Chip("목록 추가") { h.showAdd = true }
                }
                h.loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Accent) }
                h.tracks.isEmpty() -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(h.error ?: "목록을 골라 주세요", color = Sub, fontSize = 14.sp)
                    h.selected?.let { k -> Spacer(Modifier.height(8.dp)); Chip("다시 시도") { h.open(k, force = true) } }
                }
                else -> key(h.gen) { HomeList(s) }
            }
        }
    }
    if (h.showAdd) AddFeedDialog(s)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FeedChip(title: String, avatar: String?, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, badge: Int,
                     tag: String, onClick: () -> Unit, onLong: (() -> Unit)?) {
    val k = Skins.current
    Row(
        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp))
            .background(if (selected) k.accent.copy(alpha = 0.2f) else k.panel)
            .border(1.dp, if (selected) k.accent else k.line, RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(start = 4.dp, end = 12.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (avatar != null) AsyncImage(avatar, null, contentScale = ContentScale.Crop, modifier = Modifier.size(28.dp).clip(CircleShape).background(k.line))
        else Box(Modifier.size(28.dp).clip(CircleShape).background(k.line), Alignment.Center) { Icon(icon, null, Modifier.size(16.dp), tint = k.sub) }
        Spacer(Modifier.width(6.dp))
        Text(title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp),
            color = if (selected) k.accent else k.text, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        if (badge > 0) {
            Spacer(Modifier.width(6.dp))
            Box(Modifier.clip(RoundedCornerShape(9.dp)).background(k.accent).padding(horizontal = 6.dp, vertical = 1.dp).testTag("${tag}_new")) {
                Text(if (badge > 30) "30+" else "$badge", color = k.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun HomeList(s: AppState) {
    val h = s.home
    val shown = Feeds.visible(h.tracks)
    val hidden = h.tracks.size - shown.size
    val listState = rememberLazyListState()
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 5
        }.collect { near -> if (near && h.hasMore) h.loadMore() }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("homeList"), state = listState, contentPadding = PaddingValues(8.dp)) {
        item {
            HeaderBar("${h.title} · ${shown.size}곡" + (if (h.hasMore) "+" else "") + if (hidden > 0) " (긴 영상·쇼츠 ${hidden}개 숨김)" else "") {
                Chip("전체 재생") { s.setQueue(shown, 0) }
                Chip("셔플 재생") { s.setQueue(shown.shuffled(), 0) }
                Chip("대기열에 추가") { s.enqueue(shown) }
                Chip("재생목록에 추가") { s.askAdd(shown) }
                FilterChip(selected = Feeds.songsOnly, onClick = { Feeds.changeSongsOnly(!Feeds.songsOnly) },
                    label = { Text("노래만", fontSize = 13.sp) }, modifier = Modifier.testTag("songsOnly"),
                    leadingIcon = if (Feeds.songsOnly) ({ Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }) else null)
                Chip("새로 고침") { h.selected?.let { h.open(it, force = true) } }
            }
        }
        itemsIndexed(shown, key = { i, t -> "$i-${t.id}" }) { _, t ->
            TrackRow(t, highlight = s.current?.id == t.id, onClick = { s.playNow(t) }) {
                SmallIcon(Icons.Filled.Add, "대기열에 추가") { s.enqueue(listOf(t)) }
                val fav = s.isFav(t.id)
                SmallIcon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "즐겨찾기", if (fav) Accent else Sub) { s.toggleFav(t) }
                DownloadButton(t, s)
                TrackMenu(t, s)
            }
        }
        item(key = "footer") {
            Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) {
                when {
                    h.loadingMore -> CircularProgressIndicator(Modifier.size(18.dp), color = Accent, strokeWidth = 2.dp)
                    h.hasMore -> Chip("더 보기") { h.loadMore() }
                    else -> Text("마지막 곡입니다", color = Sub, fontSize = 12.sp)
                }
            }
        }
    }
}

/** 목록 추가: 유튜브 채널/재생목록 링크 또는 검색어 */
@Composable
fun AddFeedDialog(s: AppState) {
    val h = s.home
    var text by remember { mutableStateOf("") }
    val clip = LocalClipboardManager.current
    val parsed = Feeds.parse(text)
    CenterDialog(onDismiss = { h.showAdd = false }, tag = "addFeedDialog") {
        Column(Modifier.padding(20.dp)) {
            Text("홈에 목록 추가", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(6.dp))
            Text("유튜브 채널(@이름)·재생목록 링크를 붙여 넣거나, 자주 찾는 검색어를 넣으세요.", color = Sub, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("링크 또는 검색어") },
                placeholder = { Text("https://youtube.com/@melonofficial") },
                trailingIcon = { IconButton(onClick = { clip.getText()?.text?.let { text = it.trim() } }) { Icon(Icons.Filled.ContentPaste, "붙여넣기") } },
                modifier = Modifier.fillMaxWidth().testTag("feedField"))
            Text(when {
                text.isBlank() -> " "
                parsed == null -> "영상 하나짜리 링크는 목록이 아닙니다. 채널이나 재생목록 링크를 넣어 주세요."
                else -> "${parsed.kindLabel}: ${parsed.target}"
            }, color = if (text.isNotBlank() && parsed == null) Accent else Sub, fontSize = 12.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp).testTag("feedHint"))
            Spacer(Modifier.height(8.dp))
            Text("추천", color = Sub, fontSize = 12.sp)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, link) in listOf("멜론" to "https://youtube.com/@melonofficial", "엠넷" to "https://youtube.com/@playmnet",
                        "1theK" to "https://youtube.com/@1theK",
                        "한국 인기곡 Top 100" to "https://www.youtube.com/playlist?list=PL4fGSI1pDJn6jXS_Tv_N9B8Z0HTRVJE0m")) {
                    val has = Feeds.parse(link)?.let { f -> Feeds.list.any { it.key == f.key } } == true
                    FilterChip(selected = has, enabled = !has, onClick = { text = link }, label = { Text(label, fontSize = 12.sp) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { h.showAdd = false }) { Text("취소") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { if (h.add(text)) h.showAdd = false }, enabled = parsed != null, modifier = Modifier.testTag("feedOk")) { Text("추가") }
            }
        }
    }
}
