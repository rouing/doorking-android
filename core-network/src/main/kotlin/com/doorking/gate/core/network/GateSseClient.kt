package com.doorking.gate.core.network

import com.doorking.gate.core.auth.UNCONFIGURED_BASE_URL
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource

class SseHttpException(val code: Int, message: String) : IOException(message)

data class SseEvent(val event: String, val data: String)

sealed interface GateStreamEvent {
    data class JobUpdate(val job: JobDto) : GateStreamEvent
    data class StatusUpdate(val status: PortalStatusReply) : GateStreamEvent
    data class GateUpdate(val gate: GateEventPayload) : GateStreamEvent
}

interface GateEventStream {
    fun streamGateEvents(phone: String): Flow<GateStreamEvent>
    fun streamPortalEvents(phone: String): Flow<PortalStatusReply>
}

/**
 * Lightweight OkHttp-backed Server-Sent Events client for foreground gate/portal updates.
 * Derives a streaming client from `mediaOkHttpClient` with a bounded 55-second read timeout and
 * 30-second HTTP/2 ping interval so dead half-open sockets are detected quickly without contending
 * with interactive API calls, and cancels the underlying OkHttp `Call` immediately when the
 * collecting coroutine is cancelled.
 */
class GateSseClient(
    baseClient: OkHttpClient,
    private val json: Json = ApiClientFactory.json,
    private val baseUrl: String = UNCONFIGURED_BASE_URL
) : GateEventStream {

    val streamingClient: OkHttpClient = baseClient.newBuilder()
        .readTimeout(55, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    private val safeBaseUrl: String = run {
        val trimmed = baseUrl.trim().trimEnd('/')
        val candidate = if (trimmed.isEmpty()) UNCONFIGURED_BASE_URL else "$trimmed/"
        val parsed = candidate.toHttpUrlOrNull()
        if (parsed != null && parsed.encodedQuery == null && parsed.fragment == null) {
            candidate.trimEnd('/')
        } else {
            UNCONFIGURED_BASE_URL.trimEnd('/')
        }
    }

    override fun streamGateEvents(phone: String): Flow<GateStreamEvent> {
        val encoded = URLEncoder.encode(phone, Charsets.UTF_8.name())
        return flow {
            streamRaw("api/gates/$encoded/events").collect { ev ->
                when (ev.event) {
                    "job" -> {
                        val payload = runCatchingNonFatal {
                            json.decodeFromString<JobEventPayload>(ev.data)
                        }.getOrNull()
                        val job = payload?.job
                        if (job != null) {
                            emit(GateStreamEvent.JobUpdate(job))
                        }
                    }

                    "status" -> {
                        val status = runCatchingNonFatal {
                            json.decodeFromString<PortalStatusReply>(ev.data)
                        }.getOrNull()
                        if (status != null) {
                            emit(GateStreamEvent.StatusUpdate(status))
                        }
                    }

                    "gate" -> {
                        val gate = runCatchingNonFatal {
                            json.decodeFromString<GateEventPayload>(ev.data)
                        }.getOrNull()
                        if (gate != null) {
                            emit(GateStreamEvent.GateUpdate(gate))
                        }
                    }
                }
            }
        }
    }

    override fun streamPortalEvents(phone: String): Flow<PortalStatusReply> {
        val encoded = URLEncoder.encode(phone, Charsets.UTF_8.name())
        return flow {
            streamRaw("api/portal/gates/$encoded/events").collect { ev ->
                if (ev.event == "status") {
                    val status = runCatchingNonFatal {
                        json.decodeFromString<PortalStatusReply>(ev.data)
                    }.getOrNull()
                    if (status != null) {
                        emit(status)
                    }
                }
            }
        }
    }

    fun streamRaw(path: String): Flow<SseEvent> = callbackFlow {
        val normalizedPath = path.trimStart('/')
        val url = "$safeBaseUrl/$normalizedPath"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        val call = streamingClient.newCall(request)
        val readerJob = launch(Dispatchers.IO) {
            try {
                val response = call.execute()
                response.use { res ->
                    if (!res.isSuccessful) {
                        close(SseHttpException(res.code, "SSE failed (HTTP ${res.code})"))
                        return@launch
                    }
                    val body = res.body ?: run {
                        close(IOException("SSE empty response body"))
                        return@launch
                    }
                    parseSseStream(body.source()) { event ->
                        send(event)
                    }
                }
                close()
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (err: Throwable) {
                if (!isActive) {
                    call.cancel()
                } else {
                    close(err)
                }
            }
        }
        awaitClose {
            call.cancel()
            readerJob.cancel()
        }
    }
}

const val MAX_SSE_LINE_BYTES = 64 * 1024
const val MAX_SSE_EVENT_BYTES = 256 * 1024

private fun readBoundedSseLine(source: BufferedSource, maxLineBytes: Int): String? {
    if (source.exhausted()) return null
    val buf = okio.Buffer()
    var lineBytes = 0
    while (true) {
        if (!source.request(1)) {
            return if (lineBytes == 0) null else buf.readUtf8()
        }
        val inner = source.buffer
        val lfIndex = inner.indexOf('\n'.code.toByte())
        val crIndex = inner.indexOf('\r'.code.toByte())
        val eolIndex = when {
            lfIndex >= 0 && crIndex >= 0 -> minOf(lfIndex, crIndex)
            lfIndex >= 0 -> lfIndex
            crIndex >= 0 -> crIndex
            else -> -1L
        }
        if (eolIndex >= 0L) {
            if (lineBytes + eolIndex > maxLineBytes) {
                throw IOException("SSE line exceeded maximum size of $maxLineBytes bytes")
            }
            if (eolIndex > 0L) {
                buf.write(inner, eolIndex)
            }
            val terminator = inner.readByte()
            if (terminator == '\r'.code.toByte() && source.request(1) && inner.get(0) == '\n'.code.toByte()) {
                inner.readByte()
            }
            return buf.readUtf8()
        }
        val available = inner.size
        if (lineBytes + available > maxLineBytes) {
            throw IOException("SSE line exceeded maximum size of $maxLineBytes bytes")
        }
        buf.write(inner, available)
        lineBytes += available.toInt()
    }
}

suspend fun parseSseStream(
    source: BufferedSource,
    maxLineBytes: Int = MAX_SSE_LINE_BYTES,
    maxEventBytes: Int = MAX_SSE_EVENT_BYTES,
    onEvent: suspend (SseEvent) -> Unit
) {
    var eventName = ""
    val dataLines = ArrayList<String>(4)
    var dataBytes = 0
    while (true) {
        val line = readBoundedSseLine(source, maxLineBytes) ?: break
        if (line.isEmpty()) {
            if (dataLines.isNotEmpty()) {
                val event = SseEvent(
                    event = eventName.ifEmpty { "message" },
                    data = dataLines.joinToString("\n")
                )
                eventName = ""
                dataLines.clear()
                dataBytes = 0
                onEvent(event)
            } else {
                eventName = ""
                dataBytes = 0
            }
            continue
        }
        if (line.startsWith(":")) continue
        val colon = line.indexOf(':')
        val field: String
        val value: String
        if (colon == -1) {
            field = line
            value = ""
        } else {
            field = line.substring(0, colon)
            val raw = line.substring(colon + 1)
            value = if (raw.startsWith(" ")) raw.substring(1) else raw
        }
        when (field) {
            "event" -> eventName = value

            "data" -> {
                val lineBytes = value.toByteArray(Charsets.UTF_8).size + if (dataLines.isNotEmpty()) 1 else 0
                dataBytes += lineBytes
                if (dataBytes > maxEventBytes) {
                    throw IOException("SSE event exceeded maximum size of $maxEventBytes bytes")
                }
                dataLines.add(value)
            }
        }
    }
}
