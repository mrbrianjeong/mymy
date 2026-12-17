package com.jedi.ytaudio

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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

private val SPanel = Color(0xFF1A1D23)
private val SSub = Color(0xFF9AA0A6)
private val SAccent = Color(0xFFFF5C5C)
private val SBg = Color(0xFF111317)

/** 설정 화면: 다운로드/편집본 저장 위치 */
@Composable
fun SettingsDialog(onDismiss: () -> Unit) {
    var editing by remember { mutableStateOf<Storage.Kind?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = SBg) {
            Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("설정", fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "닫기") }
                }
                Spacer(Modifier.height(12.dp))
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
            }
        }
    }
    editing?.let { k -> LocationDialog(k) { editing = null } }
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
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = SBg) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${kind.label} 저장 위치", fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = cancel) { Icon(Icons.Filled.Close, "닫기") }
                }
                Spacer(Modifier.height(8.dp))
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
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = cancel) { Text("취소") }
                    Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    if (useTree) {
                        val t = tree ?: run { error = "폴더를 선택해 주세요"; return@Button }
                        Storage.set(kind, t)
                    } else {
                        Storage.set(kind, Storage.Target.Preset(base, Storage.sanitizeSub(sub)))
                    }
                    onDismiss()
                }) { Text("저장") }
                }
            }
        }
    }
}
