package com.jedi.ytaudio

import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.ln
import kotlin.math.pow

private val QBg get() = Skins.current.bg
private val QPanel get() = Skins.current.panel
private val QLine get() = Skins.current.line
private val QSub get() = Skins.current.sub
private val QAccent get() = Skins.current.accent

/**
 * 전체 화면 대화상자 공통 틀.
 * 안드로이드 15+는 창을 시스템 바 아래까지 그리므로(edge-to-edge), 창이 바 영역을 직접 받아
 * 상태 바·내비게이션 바·키보드에 가리지 않게 안쪽 여백을 둔다. 넓은 화면(폴드·태블릿)에서는 가운데 640dp.
 */
@Composable
fun FullScreenDialog(onDismiss: () -> Unit, tag: String, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = QBg) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.fillMaxHeight().widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp).testTag(tag),
                    content = content)
            }
        }
    }
}

/** 전체 화면 대화상자 위쪽 제목 줄: 닫기 + 제목 + (오른쪽 동작) */
@Composable
fun DialogTopBar(title: String, onClose: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "닫기") }
        Text(title, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EqDialog(onDismiss: () -> Unit, toast: (String) -> Unit) {
    val s = AudioFx.state
    val ctx = LocalContext.current
    var naming by remember { mutableStateOf(false) }

    FullScreenDialog(onDismiss, "eqDialog") {
        DialogTopBar("음향 효과", onDismiss) {
            Text(if (s.enabled) "켜짐" else "꺼짐", color = if (s.enabled) QAccent else QSub, fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
            Switch(checked = s.enabled, onCheckedChange = { AudioFx.set(s.copy(enabled = it)) },
                modifier = Modifier.testTag("eqSwitch"))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // 응답 곡선
            EqCurve(s, Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(10.dp)).background(QPanel))
            Spacer(Modifier.height(12.dp))

            Text("프리셋 · ${s.preset}", color = QSub, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AudioFx.allPresets().keys.forEach { name ->
                    FilterChip(selected = s.enabled && s.preset == name, onClick = { AudioFx.applyPreset(name) },
                        label = { Text(name) }, modifier = Modifier.testTag("preset_$name"))
                }
            }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { naming = true }, modifier = Modifier.testTag("savePreset")) { Text("내 프리셋으로 저장") }
                if (s.preset in AudioFx.userPresets) {
                    TextButton(onClick = { AudioFx.deleteUserPreset(s.preset); toast("'${s.preset}' 프리셋을 지웠습니다") }) { Text("이 프리셋 삭제") }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("이퀄라이저 (dB)", color = QSub, fontSize = 13.sp)
            AudioFx.BANDS.forEachIndexed { i, f ->
                LabeledSlider(
                    label = if (f >= 1000) "${(f / 1000).let { if (it % 1f == 0f) it.toInt().toString() else it.toString() }}kHz" else "${f.toInt()}Hz",
                    value = s.gains[i], range = -12f..12f, valueText = "%+.1f".format(s.gains[i]), tag = "band_$i",
                ) { v -> AudioFx.edit { it.copy(gains = it.gains.toMutableList().also { g -> g[i] = v }) } }
            }

            Spacer(Modifier.height(12.dp))
            Text("효과", color = QSub, fontSize = 13.sp)
            LabeledSlider("저음 강화", s.bass, 0f..12f, "%+.1f dB".format(s.bass), "bass") { v -> AudioFx.edit { it.copy(bass = v) } }
            LabeledSlider("공간감", s.width, 0f..2f, "${(s.width * 100).toInt()}%", "width", origin = 1f) { v -> AudioFx.edit { it.copy(width = v) } }
            Text("공간감: 100%가 원음, 높이면 좌우가 넓게 퍼지는 서라운드 느낌, 0%는 모노", color = QSub, fontSize = 11.sp,
                modifier = Modifier.padding(start = 72.dp, bottom = 4.dp))
            LabeledSlider("프리앰프", s.preamp, -12f..6f, "%+.1f dB".format(s.preamp), "preamp") { v -> AudioFx.edit { it.copy(preamp = v) } }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("이어폰 크로스피드", fontSize = 14.sp)
                    Text("좌우가 너무 갈린 곡을 이어폰으로 들을 때 피로감을 줄임", color = QSub, fontSize = 12.sp)
                }
                Switch(checked = s.crossfeed, onCheckedChange = { c -> AudioFx.edit { it.copy(crossfeed = c) } },
                    modifier = Modifier.testTag("crossfeed"))
            }
            TextButton(onClick = { AudioFx.applyPreset("플랫"); AudioFx.set(AudioFx.state.copy(preamp = 0f, crossfeed = false)) }) {
                Text("모두 초기화")
            }

            HorizontalDivider(color = QLine, modifier = Modifier.padding(vertical = 8.dp))
            // 휴대폰 자체 음향 효과(삼성 돌비 애트모스·SoundAlive 등)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(QPanel).testTag("systemFx").clickable {
                    val i = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                        .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioFx.audioSessionId)
                        .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                        .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                    try { ctx.startActivity(i) } catch (e: ActivityNotFoundException) {
                        toast("이 휴대폰에는 열 수 있는 시스템 음향 효과 화면이 없습니다. 설정 → 소리 및 진동 → 음질 및 음향 효과에서 돌비 애트모스를 켜 보세요")
                    }
                }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.SurroundSound, null, tint = QAccent)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("휴대폰 음향 효과 (돌비 애트모스 등)", fontWeight = FontWeight.SemiBold)
                    Text("돌비 애트모스는 상용 기술이라 앱에 넣을 수 없어, 휴대폰에 있는 기능을 엽니다", color = QSub, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (naming) NameDialog("내 프리셋 이름", "", onDismiss = { naming = false }) { n ->
        naming = false
        when {
            n in AudioFx.BUILT_IN || n == AudioFx.CUSTOM -> toast("기본 프리셋과 같은 이름은 쓸 수 없습니다")
            else -> { AudioFx.saveUserPreset(n); toast("'$n' 프리셋을 저장했습니다") }
        }
    }
}

/**
 * 기준점(0dB, 공간감은 100%)에서 값 쪽으로만 칠하는 슬라이더.
 * 기본 슬라이더는 왼쪽 끝부터 칠해서 0dB도 '올린 것'처럼 보이기 때문.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, valueText: String,
                          tag: String, origin: Float = 0f, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(72.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        val span = range.endInclusive - range.start
        val o = ((origin - range.start) / span).coerceIn(0f, 1f)
        Slider(
            value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f).height(36.dp).testTag(tag),
            thumb = { Box(Modifier.size(16.dp).clip(androidx.compose.foundation.shape.CircleShape).background(QAccent)) },
            track = { st ->
                Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                    val y = size.height / 2
                    val v = ((st.value - range.start) / span).coerceIn(0f, 1f)
                    drawLine(QLine, Offset(0f, y), Offset(size.width, y), strokeWidth = 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(QSub, Offset(o * size.width, y - 5.dp.toPx()), Offset(o * size.width, y + 5.dp.toPx()), strokeWidth = 1.5.dp.toPx())
                    if (kotlin.math.abs(v - o) > 0.001f) drawLine(QAccent, Offset(o * size.width, y), Offset(v * size.width, y),
                        strokeWidth = 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            },
        )
        Text(valueText, fontSize = 12.sp, color = QSub, modifier = Modifier.width(64.dp).padding(start = 6.dp), maxLines = 1)
    }
}

/** 현재 설정의 주파수 응답 곡선(20Hz~20kHz, ±15dB) */
@Composable
fun EqCurve(s: EqSettings, modifier: Modifier) {
    val dsp = remember(s) { EqDsp(48000, 2).also { it.configure(s.copy(preamp = 0f)) } }
    Canvas(modifier.testTag("eqCurve")) {
        val w = size.width; val h = size.height
        drawLine(QLine, Offset(0f, h / 2), Offset(w, h / 2), strokeWidth = 1.5f)
        val path = Path()
        val steps = 120
        for (k in 0..steps) {
            val f = 20.0 * (20000.0 / 20.0).pow(k / steps.toDouble())
            val db = if (s.enabled) dsp.shapeDb(f) else 0.0
            val x = (ln(f / 20.0) / ln(1000.0)).toFloat() * w
            val y = (h / 2 - (db / 15.0).toFloat().coerceIn(-1f, 1f) * (h / 2 - 6))
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, if (s.enabled) QAccent else QSub, style = Stroke(width = 4f))
    }
}
