package com.jedi.ytaudio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.sqrt

private val EBg get() = Skins.current.bg
private val EPanel get() = Skins.current.panel
private val ESub get() = Skins.current.sub
private val EAccent get() = Skins.current.accent

/** 0.1초 단위 시간 표시 */
fun fmtPrecise(ms: Long): String {
    val t = ms.coerceAtLeast(0)
    val m = t / 60000; val s = t % 60000 / 1000; val d = t % 1000 / 100
    return "%d:%02d.%d".format(m, s, d)
}

/** 파형: 오디오를 디코딩해 구간별 RMS를 구한다(실패하면 null) */
object Waveform {
    fun load(ctx: Context, uri: Uri, durationMs: Long, bins: Int = 240): FloatArray? = runCatching {
        if (durationMs <= 0 || durationMs > 30 * 60_000) return null
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        val ti = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(ti)
        val fmt = ex.getTrackFormat(ti)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val sums = DoubleArray(bins)
        val counts = IntArray(bins)
        val info = MediaCodec.BufferInfo()
        val durUs = durationMs * 1000
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(5_000)
                    if (ii >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(ii)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 5_000)
                if (oi >= 0) {
                    if (info.size > 0) {
                        val sb = codec.getOutputBuffer(oi)!!.asShortBuffer()
                        val bin = ((info.presentationTimeUs * bins) / durUs).toInt().coerceIn(0, bins - 1)
                        var i = 0
                        while (i < sb.limit()) { // 16개 중 1개만 샘플링(속도)
                            val v = sb.get(i).toDouble()
                            sums[bin] += v * v; counts[bin]++
                            i += 16
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec.stop(); codec.release(); ex.release()
        }
        val rms = FloatArray(bins) { if (counts[it] > 0) sqrt(sums[it] / counts[it]).toFloat() else 0f }
        val mx = rms.maxOrNull()?.takeIf { it > 0f } ?: 1f
        FloatArray(bins) { rms[it] / mx }
    }.getOrNull()
}

/** 구간 편집 화면 */
@OptIn(UnstableApi::class)
@Composable
fun EditorDialog(s: AppState, item: Downloads.Saved, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val uri = remember(item) { Uri.parse(item.uri) }
    val player = remember(item) { ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(uri)); prepare() } }
    val preview = remember(player) { SectionPreview(player) }
    DisposableEffect(player) { onDispose { preview.release(); player.release() } }
    LaunchedEffect(Unit) { s.controller?.pause() } // 본 플레이어는 멈춘다

    var duration by remember { mutableLongStateOf(0L) }
    var position by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf(0f..1f) }      // 선택 구간 (0..1 비율)
    var previewing by remember { mutableStateOf(false) }  // 구간 미리듣기 중
    var cutMode by remember { mutableStateOf(false) }     // false: 구간 남기기, true: 구간 잘라내기
    var wave by remember { mutableStateOf<FloatArray?>(null) }
    var waveLoading by remember { mutableStateOf(true) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableIntStateOf(0) }
    var transformer by remember { mutableStateOf<Transformer?>(null) }
    var showLocation by remember { mutableStateOf(false) }
    var fadeIn by remember { mutableStateOf(false) }      // 시작 1초 페이드 인
    var fadeOut by remember { mutableStateOf(true) }      // 끝 2초 페이드 아웃(잘라낸 끝이 뚝 끊기지 않게)
    var outName by remember { mutableStateOf("") }

    val startMs = (range.start * duration).toLong()
    val endMs = (range.endInclusive * duration).toLong()
    val resultMs = if (cutMode) duration - (endMs - startMs) else endMs - startMs
    val defaultName = item.track.title + " [" + (if (cutMode) "${fmt(startMs)}~${fmt(endMs)} 삭제" else "${fmt(startMs)}~${fmt(endMs)}") + "]"

    // 재생 위치·길이 추적(화면 표시용). 구간 멈춤/건너뛰기는 SectionPreview가 정확한 위치에서 처리한다
    LaunchedEffect(player) {
        preview.onFinished = { previewing = false }
        while (true) {
            if (duration <= 0) {
                // 길이 정보가 없는 파일이면 곡 정보의 길이를 쓴다
                if (player.duration > 0) duration = player.duration
                else if (player.playbackState == Player.STATE_READY && item.track.duration > 0) duration = item.track.duration * 1000
            }
            position = player.currentPosition
            playing = player.isPlaying
            delay(50)
        }
    }
    // 미리듣기 중에 구간이나 방식을 바꾸면 미리듣기를 멈춘다
    LaunchedEffect(range, cutMode) {
        if (preview.active) { preview.cancel(); player.pause(); previewing = false }
    }
    fun stopPreview() { preview.cancel(); previewing = false }
    LaunchedEffect(duration) {
        if (duration > 0) {
            wave = withContext(Dispatchers.Default) { Waveform.load(ctx, uri, duration) }
            waveLoading = false
        }
    }
    LaunchedEffect(exporting) {
        val holder = ProgressHolder()
        while (exporting) {
            transformer?.let { if (it.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) exportProgress = holder.progress }
            delay(200)
        }
    }

    fun setStart(ms: Long) { if (duration > 0) range = (ms.coerceIn(0, endMs - 500).toFloat() / duration)..range.endInclusive }
    fun setEnd(ms: Long) { if (duration > 0) range = range.start..(ms.coerceIn(startMs + 500, duration).toFloat() / duration) }

    fun export() {
        if (duration <= 0 || resultMs < 500) return s.toast("구간이 너무 짧습니다")
        stopPreview()
        player.pause()
        val plan = TrimPlan.of(cutMode, startMs, endMs, duration, if (fadeIn) 1000 else 0, if (fadeOut) 2000 else 0)
        if (plan.parts.isEmpty()) return s.toast("남는 구간이 없습니다")
        val out = File(ctx.cacheDir, "edit_${System.currentTimeMillis()}.m4a")
        val title = outName.trim().ifEmpty { defaultName }
        exportProgress = 0
        exporting = true
        transformer = Trimmer.export(ctx, uri, plan, out, object : Trimmer.Callback {
            override fun onDone(out: File) {
                exporting = false
                Downloads.addEdited(item.track, title, out, plan.resultMs)
                onClose()
            }
            override fun onError(message: String) {
                exporting = false
                s.toast("편집 저장 실패: $message")
            }
        })
    }

    FullScreenDialog({ if (!exporting) onClose() }, "editorDialog") {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("구간 편집", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(item.track.title, color = ESub, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { if (!exporting) onClose() }) { Icon(Icons.Filled.Close, "닫기") }
                }
                Spacer(Modifier.height(16.dp))

                // 파형 + 선택 구간 + 재생 위치. 탭하면 그 위치로 이동
                Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(10.dp)).background(EPanel)) {
                    Canvas(Modifier.fillMaxSize().pointerInput(duration) {
                        detectTapGestures { o -> if (duration > 0) { stopPreview(); player.seekTo((o.x / size.width * duration).toLong()) } }
                    }) {
                        val w = size.width; val h = size.height
                        val x0 = range.start * w; val x1 = range.endInclusive * w
                        val sel = if (cutMode) EAccent.copy(alpha = 0.2f) else Skins.current.text.copy(alpha = 0.12f)
                        drawRect(sel, Offset(x0, 0f), Size(x1 - x0, h))
                        val wv = wave
                        if (wv != null) {
                            val bw = w / wv.size
                            wv.forEachIndexed { i, v ->
                                val x = i * bw + bw / 2
                                val inSel = x in x0..x1
                                val kept = if (cutMode) !inSel else inSel
                                val bh = max(2f, v * h * 0.85f)
                                drawLine(if (kept) EAccent else Skins.current.sub.copy(alpha = 0.5f), Offset(x, (h - bh) / 2), Offset(x, (h + bh) / 2), strokeWidth = max(1f, bw * 0.6f))
                            }
                        } else {
                            drawLine(Skins.current.sub.copy(alpha = 0.5f), Offset(0f, h / 2), Offset(w, h / 2), strokeWidth = 2f)
                        }
                        drawLine(Skins.current.text, Offset(x0, 0f), Offset(x0, h), strokeWidth = 3f)
                        drawLine(Skins.current.text, Offset(x1, 0f), Offset(x1, h), strokeWidth = 3f)
                        if (duration > 0) {
                            val px = position.toFloat() / duration * w
                            drawLine(Color(0xFF64B5F6), Offset(px, 0f), Offset(px, h), strokeWidth = 2f)
                        }
                    }
                    if (waveLoading) Text("파형 분석 중…", color = ESub, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
                }

                SectionSlider(range) { r -> if (duration <= 0 || (r.endInclusive - r.start) * duration >= 500) range = r }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TimeAdjust("시작", startMs, { setStart(it) }, { setStart(position) })
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("현재 위치", color = ESub, fontSize = 12.sp)
                        Text(fmtPrecise(position), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    }
                    TimeAdjust("끝", endMs, { setEnd(it) }, { setEnd(position) })
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { stopPreview(); player.seekTo((startMs - 3000).coerceAtLeast(0)); player.play() }) { Text("시작 3초 전부터") }
                    FilledIconButton(onClick = { stopPreview(); if (player.isPlaying) player.pause() else player.play() },
                        modifier = Modifier.size(52.dp)) {
                        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "재생")
                    }
                    Button(onClick = {
                        if (previewing) { stopPreview(); player.pause() }
                        else { preview.start(startMs, endMs, cutMode); previewing = true }
                    }) {
                        Text(if (previewing) "■ 정지" else if (cutMode) "결과 듣기" else "선택 구간 듣기")
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text("편집 방식", color = ESub, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !cutMode, onClick = { cutMode = false }, label = { Text("선택 구간만 남기기") })
                    FilterChip(selected = cutMode, onClick = { cutMode = true }, label = { Text("선택 구간 잘라내기") })
                }
                Text(
                    "결과 길이 ${fmtPrecise(resultMs)} (원본 ${fmtPrecise(duration)}) · 원본은 그대로 두고 새 파일로 저장합니다",
                    color = ESub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                )

                Spacer(Modifier.height(12.dp))
                Text("부드럽게", color = ESub, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = fadeIn, onClick = { fadeIn = !fadeIn }, label = { Text("시작 페이드 인 1초") },
                        modifier = Modifier.testTag("fadeIn"))
                    FilterChip(selected = fadeOut, onClick = { fadeOut = !fadeOut }, label = { Text("끝 페이드 아웃 2초") },
                        modifier = Modifier.testTag("fadeOut"))
                }
                if (cutMode) Text("잘라낸 부분을 이어붙이는 곳은 자동으로 짧게 다듬어 '툭' 소리가 나지 않게 합니다", color = ESub, fontSize = 11.sp)

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = outName, onValueChange = { outName = it }, singleLine = true,
                    label = { Text("저장할 이름") }, placeholder = { Text(defaultName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth().testTag("editName"),
                )

                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("저장 위치", color = ESub, fontSize = 12.sp)
                        Text(Storage.describe(Storage.get(Storage.Kind.EDIT)), fontSize = 14.sp)
                    }
                    TextButton(onClick = { showLocation = true }, enabled = !exporting) { Text("변경") }
                }
                Spacer(Modifier.height(8.dp))
                if (exporting) {
                    LinearProgressIndicator(progress = { exportProgress / 100f }, modifier = Modifier.fillMaxWidth(), color = EAccent)
                    Text("저장 중… $exportProgress%", color = ESub, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                } else {
                    Button(onClick = { export() }, modifier = Modifier.fillMaxWidth().height(50.dp), enabled = duration > 0) {
                        Text("새 파일로 저장", fontSize = 16.sp)
                    }
                }
                if (showLocation) LocationDialog(Storage.Kind.EDIT) { showLocation = false }
                Spacer(Modifier.height(24.dp))
            }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SectionSlider(range: ClosedFloatingPointRange<Float>, onChange: (ClosedFloatingPointRange<Float>) -> Unit) {
    val colors = SliderDefaults.colors(thumbColor = Skins.current.text, activeTrackColor = EAccent, inactiveTrackColor = Skins.current.line)
    val thumb: @Composable (RangeSliderState) -> Unit = {
        Box(Modifier.size(20.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Skins.current.text))
    }
    RangeSlider(
        value = range, onValueChange = onChange, colors = colors,
        modifier = Modifier.fillMaxWidth().testTag("sectionSlider"),
        startThumb = thumb, endThumb = thumb,
        track = { st ->
            SliderDefaults.Track(rangeSliderState = st, modifier = Modifier.height(6.dp), colors = colors,
                drawStopIndicator = null, thumbTrackGapSize = 0.dp, trackInsideCornerSize = 3.dp)
        },
    )
}

@Composable
private fun TimeAdjust(label: String, ms: Long, set: (Long) -> Unit, setCurrent: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = ESub, fontSize = 12.sp)
        Text(fmtPrecise(ms), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Row {
            TextButton(onClick = { set(ms - 100) }, contentPadding = PaddingValues(6.dp, 0.dp)) { Text("−0.1") }
            TextButton(onClick = { set(ms + 100) }, contentPadding = PaddingValues(6.dp, 0.dp)) { Text("+0.1") }
        }
        TextButton(onClick = setCurrent, contentPadding = PaddingValues(6.dp, 0.dp)) { Text("현재 위치로", fontSize = 12.sp) }
    }
}
