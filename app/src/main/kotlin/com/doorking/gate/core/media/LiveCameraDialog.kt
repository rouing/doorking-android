package com.doorking.gate.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.os.Trace
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.doorking.gate.core.network.CameraChannelDto
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.push.PerfTraceHandle
import com.doorking.gate.core.ui.components.ErrorBanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

private const val MAX_MJPEG_FRAME_BYTES = 4 * 1024 * 1024
private const val MAX_DECODE_DIMENSION_PX = 1280
private const val MIN_FRAME_INTERVAL_MS = 40L

/**
 * Live MJPEG camera viewer backed by `GET /api/gates/{phone}/cameras/live/{channel}`.
 * Streams authenticated multipart JPEG frames off the main thread while `STARTED` and cleanly aborts on stop/close.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveCameraDialog(
    serverUrl: String,
    gatePhone: String,
    channels: List<CameraChannelDto>,
    okHttpClient: OkHttpClient,
    onDismiss: () -> Unit,
) {
    if (channels.isEmpty()) {
        SideEffect { onDismiss() }
        return
    }
    var selectedChannel by remember { mutableIntStateOf(channels.first().channel) }
    var highQuality by remember { mutableStateOf(false) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var currentFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    var connecting by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val appContext = LocalContext.current.applicationContext
    val streamingClient = remember(okHttpClient) {
        okHttpClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
    val base = serverUrl.trimEnd('/')
    val streamUrl = "$base/api/gates/$gatePhone/cameras/live/$selectedChannel?quality=${if (highQuality) "high" else "low"}"

    LaunchedEffect(streamUrl, retryNonce, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            connecting = true
            error = null
            val traceRef = AtomicReference<PerfTraceHandle?>(
                FirebaseHelper.startTrace(appContext, "media_load")?.apply {
                    putAttribute("type", "live_mjpeg")
                },
            )
            val call = streamingClient.newCall(Request.Builder().url(streamUrl).get().build())
            val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
            val decoder = MjpegFrameDecoder()
            try {
                withContext(Dispatchers.IO) {
                    val response = call.execute()
                    response.use { res ->
                        if (!res.isSuccessful) {
                            traceRef.getAndSet(null)?.let { trace ->
                                trace.putAttribute("outcome", "error")
                                trace.stop()
                            }
                            error = "Camera stream failed (HTTP ${res.code})"
                            connecting = false
                            return@withContext
                        }
                        val stream = res.body?.byteStream() ?: run {
                            traceRef.getAndSet(null)?.let { trace ->
                                trace.putAttribute("outcome", "error")
                                trace.stop()
                            }
                            error = "Empty camera stream"
                            connecting = false
                            return@withContext
                        }
                        var lastFrameMs = Long.MIN_VALUE
                        readMjpegFrames(stream) { bytes, length ->
                            val now = SystemClock.elapsedRealtime()
                            if (lastFrameMs != Long.MIN_VALUE && now - lastFrameMs < MIN_FRAME_INTERVAL_MS) {
                                return@readMjpegFrames isActive
                            }
                            val imageBitmap = decoder.decode(bytes, length)
                            if (imageBitmap != null) {
                                traceRef.getAndSet(null)?.let { trace ->
                                    trace.putAttribute("outcome", "ok")
                                    trace.stop()
                                }
                                lastFrameMs = now
                                currentFrame = imageBitmap
                                if (connecting) connecting = false
                            }
                            isActive
                        }
                    }
                }
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (t: Throwable) {
                if (isActive) {
                    traceRef.getAndSet(null)?.let { trace ->
                        trace.putAttribute("outcome", "error")
                        trace.stop()
                    }
                    error = t.message ?: "Live camera connection ended"
                    connecting = false
                }
            } finally {
                traceRef.getAndSet(null)?.stop()
                cancelHandle.dispose()
                call.cancel()
                currentFrame = null
                decoder.clear()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val activeName = channels.firstOrNull { it.channel == selectedChannel }?.name
                        ?.ifBlank { "Channel $selectedChannel" } ?: "Live Camera"
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Live Camera", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "$activeName · ${if (highQuality) "High quality" else "Standard"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { retryNonce++ }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Reconnect live view")
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close live camera")
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    LiveFrameImage(
                        frameProvider = { currentFrame },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (connecting) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(color = Color.White)
                            Text(
                                "Connecting to camera…",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                        }
                    }
                }

                if (error != null) {
                    ErrorBanner(error!!, onRetry = { retryNonce++ })
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    channels.forEach { ch ->
                        val sel = ch.channel == selectedChannel
                        Surface(
                            onClick = {
                                if (!sel) {
                                    currentFrame = null
                                    selectedChannel = ch.channel
                                }
                            },
                            shape = CircleShape,
                            color = if (sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (sel) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Text(
                                text = ch.name.ifBlank { "Ch ${ch.channel}" },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                    Surface(
                        onClick = {
                            currentFrame = null
                            highQuality = !highQuality
                        },
                        shape = CircleShape,
                        color = if (highQuality) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = if (highQuality) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = if (highQuality) "HD" else "SD",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveFrameImage(
    frameProvider: () -> ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .semantics { contentDescription = "Live gate camera feed" }
            .drawBehind {
                val frame = frameProvider() ?: return@drawBehind
                val srcW = frame.width
                val srcH = frame.height
                val canvasW = size.width
                val canvasH = size.height
                if (srcW <= 0 || srcH <= 0 || canvasW <= 0f || canvasH <= 0f) return@drawBehind
                val scale = minOf(canvasW / srcW.toFloat(), canvasH / srcH.toFloat())
                val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
                val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
                val dstX = ((canvasW - dstW) / 2f).roundToInt()
                val dstY = ((canvasH - dstH) / 2f).roundToInt()
                drawImage(
                    image = frame,
                    dstOffset = IntOffset(dstX, dstY),
                    dstSize = IntSize(dstW, dstH),
                )
            },
    )
}

private class MjpegFrameBuffer(initialCapacity: Int = 65536) {
    var data: ByteArray = ByteArray(initialCapacity)
        private set
    var size: Int = 0
        private set

    fun startWithSoi() {
        if (data.size < 2) data = ByteArray(65536)
        data[0] = 0xFF.toByte()
        data[1] = 0xD8.toByte()
        size = 2
    }

    fun append(src: ByteArray, offset: Int, len: Int): Boolean {
        if (len <= 0) return true
        val needed = size + len
        if (needed > MAX_MJPEG_FRAME_BYTES) {
            size = 0
            return false
        }
        if (needed > data.size) {
            var nextCap = data.size
            while (nextCap < needed) {
                nextCap = (nextCap shl 1).coerceAtMost(MAX_MJPEG_FRAME_BYTES)
            }
            data = data.copyOf(nextCap)
        }
        System.arraycopy(src, offset, data, size, len)
        size = needed
        return true
    }
}

private class MjpegFrameDecoder(
    private val maxDimensionPx: Int = MAX_DECODE_DIMENSION_PX,
) {
    private val boundsOpts = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
    }
    private val decodeOpts = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.RGB_565
        inMutable = true
    }
    private val pool = arrayOfNulls<Bitmap>(2)
    private var nextSlot = 0

    fun decode(bytes: ByteArray, length: Int): ImageBitmap? {
        Trace.beginSection("Doorking:MjpegDecode")
        return try {
            boundsOpts.outWidth = 0
            boundsOpts.outHeight = 0
            BitmapFactory.decodeByteArray(bytes, 0, length, boundsOpts)
            val srcWidth = boundsOpts.outWidth
            val srcHeight = boundsOpts.outHeight
            if (srcWidth <= 0 || srcHeight <= 0) return null

            var sampleSize = 1
            while ((srcWidth / sampleSize) > maxDimensionPx || (srcHeight / sampleSize) > maxDimensionPx) {
                sampleSize *= 2
            }
            val targetWidth = (srcWidth / sampleSize).coerceAtLeast(1)
            val targetHeight = (srcHeight / sampleSize).coerceAtLeast(1)

            val slot = nextSlot
            val candidate = pool[slot]?.takeIf { bmp ->
                !bmp.isRecycled &&
                    bmp.isMutable &&
                    bmp.config == Bitmap.Config.RGB_565 &&
                    bmp.width == targetWidth &&
                    bmp.height == targetHeight
            }

            decodeOpts.inSampleSize = sampleSize
            decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565
            decodeOpts.inMutable = true
            decodeOpts.inBitmap = candidate

            val decoded = try {
                BitmapFactory.decodeByteArray(bytes, 0, length, decodeOpts)
            } catch (_: IllegalArgumentException) {
                decodeOpts.inBitmap = null
                BitmapFactory.decodeByteArray(bytes, 0, length, decodeOpts)
            } finally {
                decodeOpts.inBitmap = null
            } ?: return null

            if (decoded.isMutable && decoded.config == Bitmap.Config.RGB_565) {
                pool[slot] = decoded
                nextSlot = (slot + 1) and 1
            }
            decoded.asImageBitmap()
        } finally {
            Trace.endSection()
        }
    }

    fun clear() {
        pool[0] = null
        pool[1] = null
        nextSlot = 0
    }
}

/**
 * Extracts raw JPEG frames (`0xFF 0xD8` .. `0xFF 0xD9`) from an MJPEG stream into a bounded
 * unsynchronized byte buffer using bulk `System.arraycopy` slices.
 */
private fun readMjpegFrames(input: InputStream, onFrame: (ByteArray, Int) -> Boolean) {
    val buf = ByteArray(8192)
    val frame = MjpegFrameBuffer(65536)
    var inFrame = false
    var prev = -1

    while (true) {
        val read = input.read(buf)
        if (read <= 0) break
        var copyStart = if (inFrame) 0 else -1
        var i = 0
        while (i < read) {
            val b = buf[i].toInt() and 0xFF
            if (!inFrame) {
                if (prev == 0xFF && b == 0xD8) {
                    frame.startWithSoi()
                    inFrame = true
                    copyStart = i + 1
                }
            } else {
                if (prev == 0xFF && b == 0xD9) {
                    val ok = frame.append(buf, copyStart, i - copyStart + 1)
                    inFrame = false
                    copyStart = -1
                    if (ok && !onFrame(frame.data, frame.size)) return
                }
            }
            prev = b
            i++
        }
        if (inFrame && copyStart in 0 until read) {
            if (!frame.append(buf, copyStart, read - copyStart)) {
                inFrame = false
            }
        }
    }
}
