package dev.otolyric

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

private suspend fun decodePeaks(context: Context, source: String, duration: Long): FloatArray {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, Uri.parse(source), null)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val peaks = FloatArray(4096)
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!inputEnded) {
                    val input = codec.dequeueInputBuffer(5000)
                    if (input >= 0) {
                        val count = extractor.readSampleData(requireNotNull(codec.getInputBuffer(input)), 0)
                        inputEnded = count < 0
                        codec.queueInputBuffer(input, 0, max(0, count), extractor.sampleTime.coerceAtLeast(0),
                            if (inputEnded) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!inputEnded) extractor.advance()
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 5000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val pcm = codec.outputFormat
                    channels = pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rate = pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    encoding = if (pcm.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        pcm.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    require(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT)
                }
                if (output < 0) continue
                val buffer = codec.getOutputBuffer(output)?.order(ByteOrder.nativeOrder())
                if (buffer != null) {
                    val stride = channels * if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                    for (frame in 0 until info.size / stride step 8) {
                        val offset = info.offset + frame * stride
                        val amplitude = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) abs(buffer.getFloat(offset))
                            else abs(buffer.getShort(offset).toInt()) / 32768f
                        val time = info.presentationTimeUs + frame * 1000000L / rate
                        val bin = (time * peaks.size / (duration * 1000)).coerceIn(0, peaks.lastIndex.toLong()).toInt()
                        peaks[bin] = max(peaks[bin], amplitude)
                    }
                }
                codec.releaseOutputBuffer(output, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return peaks
            }
        } finally { codec.release() }
    } finally { extractor.release() }
}

@Composable
internal fun Waveform(studio: Studio, position: Long) {
    val context = LocalContext.current
    val source = studio.source
    val duration = studio.duration
    var peaks by remember(source, duration) { mutableStateOf<FloatArray?>(null) }
    LaunchedEffect(source, duration) {
        if (duration > 0) peaks = withContext(Dispatchers.IO) {
            try { decodePeaks(context, source, duration) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
    }
    var zoom by remember(source) { mutableFloatStateOf(1f) }
    val span = (duration / zoom).toLong().coerceAtLeast(1)
    val start = (position - span / 2).coerceIn(0, (duration - span).coerceAtLeast(0))
    val currentStart by rememberUpdatedState(start)
    val currentSpan by rememberUpdatedState(span)
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.outline
    Canvas(Modifier.fillMaxWidth().height(48.dp).semantics {
        contentDescription = "Audio waveform, ${zoom.toInt()} times zoom"
        customActions = listOf(
            CustomAccessibilityAction("Zoom in") { zoom = (zoom * 2).coerceAtMost(16f); true },
            CustomAccessibilityAction("Zoom out") { zoom = (zoom / 2).coerceAtLeast(1f); true })
    }.pointerInput(source, duration) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val origin = currentStart
            val window = currentSpan
            var pinched = false
            var x = down.position.x
            do {
                val event = awaitPointerEvent()
                if (event.changes.count { it.pressed } >= 2) {
                    pinched = true
                    zoom = (zoom * event.calculateZoom()).coerceIn(1f, 16f)
                }
                x = event.changes.first().position.x
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            if (!pinched && duration > 0) {
                studio.seek((origin + x / size.width * window).toLong().coerceIn(0, duration))
            }
        }
    }) {
        if (duration <= 0) return@Canvas
        val cursor = (position - start).toFloat() / span * size.width
        val samples = peaks
        drawLine(muted, Offset(0f, center.y), Offset(size.width, center.y))
        if (samples != null) {
            var x = 0f
            while (x < size.width) {
                val bin = ((start + x / size.width * span) / duration * samples.size).toInt().coerceIn(samples.indices)
                val height = max(1f, samples[bin].coerceAtMost(1f) * center.y)
                drawLine(if (x <= cursor) primary else muted, Offset(x, center.y - height),
                    Offset(x, center.y + height), 2.dp.toPx())
                x += 4.dp.toPx()
            }
        }
        drawLine(primary, Offset(cursor, 0f), Offset(cursor, size.height), 1.dp.toPx())
    }
}
