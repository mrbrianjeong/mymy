package com.jedi.ytaudio

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val SPanel get() = Skins.current.panel
private val SSub get() = Skins.current.sub
private val SAccent get() = Skins.current.accent
private val SBg get() = Skins.current.bg

/** 설정 화면: 다운로드/편집본 저장 위치 */
@Composable
fun SettingsDialog(onDismiss: () -> Unit) {
    var editing by remember { mutableStateOf<Storage.Kind?>(null) }
    FullScreenDialog(onDismiss, "settingsDialog") {
        DialogTopBar("설정", onDismiss)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(4.dp))
                Text("스킨", color = SSub, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                SkinPicker()
                Spacer(Modifier.height(16.dp))
                Text("오디오 언어", color = SSub, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                LanguagePrefRow()
                Spacer(Modifier.height(16.dp))
                Text("저장 위치", color = SSub, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Storage.Kind.entries.forEach { k ->
                    LocationRow(k) { editing = k }
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    "· 위치를 바꿔도 이미 저장한 곡은 원래 자리에 그대로 있고, '저장됨' 탭에서 계속 재생됩니다.\n" +
                        "· Music·Download 같은 표준 폴더는 다른 음악 앱에도 바로 나타납니다.\n" +
                        "· 직접 고른 폴더(SD카드 등)는 기기에 따라 다른 음악 앱에 늦게 나타날 수 있습니다.",
                    color = SSub, fontSize = 12.sp, lineHeight = 18.sp,
                )
                Spacer(Modifier.height(24.dp))
            }
    }
    editing?.let { k -> LocationDialog(k) { editing = null } }
}

/** 스킨 고르기: 배경·강조색 견본 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkinPicker() {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(SPanel).padding(14.dp, 12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Skins.ALL.forEach { k ->
                val sel = Skins.current.name == k.name
                Column(
                    Modifier.width(72.dp).clip(RoundedCornerShape(10.dp)).testTag("skin_${k.name}")
                        .clickable { Skins.select(k) }.padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(k.bg)
                        .border(if (sel) 3.dp else 1.dp, if (sel) k.accent else SSub.copy(alpha = 0.4f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.size(18.dp).clip(CircleShape).background(k.accent))
                    }
                    Text(k.name, fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center, lineHeight = 13.sp,
                        color = if (sel) SAccent else SSub, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("전체 재생 화면에 앨범 색 사용", fontSize = 14.sp)
                Text("곡의 표지 색으로 배경이 바뀝니다", color = SSub, fontSize = 12.sp)
            }
            Switch(checked = Skins.albumTint, onCheckedChange = { Skins.changeAlbumTint(it) }, modifier = Modifier.testTag("albumTint"))
        }
    }
}

/** 기본 오디오 언어: 유튜브 자동 더빙(다국어 오디오)이 있는 영상에서 어떤 언어로 들을지 */
@Composable
fun LanguagePrefRow() {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(SPanel).padding(14.dp, 12.dp)) {
        Text("기본으로 들을 언어", fontWeight = FontWeight.SemiBold)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AudioLang.Pref.entries.forEach { p ->
                FilterChip(selected = AudioLang.pref == p, onClick = { AudioLang.changePref(p) },
                    label = { Text(p.label) }, modifier = Modifier.testTag("langPref_${p.code}"))
            }
        }
        Text(
            "일부 영상에는 원본 외에 유튜브 자동 더빙(영어 등) 소리가 있습니다. 한국어: 한국어 소리를 먼저(없으면 원본), " +
                "원본 언어: 항상 원래 소리, 영어: 영어 더빙을 먼저. 곡마다 재생 막대의 언어 표시를 눌러 바꿀 수 있습니다.",
            color = SSub, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** 현재 위치 한 줄 + 변경 */
@Composable
fun LocationRow(kind: Storage.Kind, onChange: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(SPanel).clickable(onClick = onChange).padding(14.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Folder, null, tint = SAccent)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("${kind.label} 저장 위치", fontWeight = FontWeight.SemiBold)
            Text(Storage.describe(Storage.get(kind)), color = SSub, fontSize = 13.sp)
        }
        Text("변경", color = SAccent, fontSize = 14.sp)
    }
}

/** 저장 위치 선택 대화상자 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocationDialog(kind: Storage.Kind, onDismiss: () -> Unit) {
    val current = Storage.get(kind)
    val preset = current as? Storage.Target.Preset ?: Storage.DEFAULT
    var useTree by remember { mutableStateOf(current is Storage.Target.Tree) }
    var base by remember { mutableStateOf(preset.base) }
    var sub by remember { mutableStateOf(preset.sub) }
    var tree by remember { mutableStateOf(current as? Storage.Target.Tree) }
    var error by remember { mutableStateOf<String?>(null) }
    val legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { Storage.takeTree(uri) }
                .onSuccess { tree = it; useTree = true; error = null }
                .onFailure { error = "이 폴더는 쓸 수 없습니다: ${it.message}" }
        }
    }

    val cancel = { tree?.let { Storage.releaseIfUnused(it) }; onDismiss() }
    fun save() {
        if (useTree) {
            val t = tree ?: run { error = "폴더를 선택해 주세요"; return }
            Storage.set(kind, t)
        } else {
            Storage.set(kind, Storage.Target.Preset(base, Storage.sanitizeSub(sub)))
        }
        Downloads.rescan()
        onDismiss()
    }
    // 저장/취소는 위쪽 제목 줄에 둔다 → 화면 아래 내비게이션 바와 겹칠 일이 없다
    FullScreenDialog(cancel, "locationDialog") {
        DialogTopBar("${kind.label} 저장 위치", cancel) {
            Button(onClick = { save() }, modifier = Modifier.testTag("locationSave")) { Text("저장") }
        }
                Box(Modifier.weight(1f)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            // ① 표준 폴더
                            Row(Modifier.fillMaxWidth().clickable { useTree = false }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = !useTree, onClick = { useTree = false })
                                Text("표준 폴더", fontWeight = FontWeight.SemiBold)
                            }
                            if (!useTree) {
                                if (legacy) {
                                    Text("이 기기(안드로이드 9 이하)에서는 앱 전용 폴더 안의 하위 폴더에 저장됩니다. 다른 곳에 저장하려면 '폴더 직접 선택'을 쓰세요.",
                                        color = SSub, fontSize = 12.sp)
                                } else {
                                    FlowRow(Modifier.fillMaxWidth().testTag("baseChips"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Storage.BASES.forEach { b ->
                                            FilterChip(selected = base == b, onClick = { base = b }, label = { Text(b) })
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = sub, onValueChange = { sub = it }, singleLine = true,
                                    label = { Text("하위 폴더 (비우면 바로 아래)") },
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                )
                                Text("저장 경로: " + Storage.describe(Storage.Target.Preset(base, Storage.sanitizeSub(sub))),
                                    color = SSub, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                            }

                            Spacer(Modifier.height(10.dp))
                            // ② 직접 선택
                            Row(Modifier.fillMaxWidth().clickable { useTree = true }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = useTree, onClick = { useTree = true })
                                Text("폴더 직접 선택 (SD카드 포함)", fontWeight = FontWeight.SemiBold)
                            }
                            if (useTree) {
                                Text(tree?.let { Storage.describe(it) } ?: "아직 선택하지 않았습니다", color = SSub, fontSize = 13.sp)
                                OutlinedButton(onClick = { picker.launch(null) }, modifier = Modifier.padding(top = 6.dp)) {
                                    Icon(Icons.Filled.Folder, null); Spacer(Modifier.width(6.dp)); Text("폴더 선택…")
                                }
                                Text("저장공간 최상위, Download 최상위, Android/data 폴더는 안드로이드 정책상 고를 수 없습니다(그 안의 하위 폴더는 가능).",
                                    color = SSub, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                            }

                            if (kind == Storage.Kind.EDIT) {
                                TextButton(onClick = {
                                    when (val d = Storage.get(Storage.Kind.DOWNLOAD)) {
                                        is Storage.Target.Preset -> { useTree = false; base = d.base; sub = d.sub }
                                        is Storage.Target.Tree -> { useTree = true; tree = d }
                                    }
                                }) { Text("다운로드 위치와 같게") }
                            }
                            error?.let { Text(it, color = SAccent, fontSize = 12.sp) }
                        }
                }
    }
}
