package com.doorking.gate.feature.admin

import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BridgeRegisterRequest
import com.doorking.gate.core.network.BridgeReply
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.GateLoginDto
import com.doorking.gate.core.network.GateLoginUpdateRequest
import com.doorking.gate.core.network.GatePrefsDto
import com.doorking.gate.core.network.SettingsReply
import com.doorking.gate.core.network.SettingsSaveReply
import com.doorking.gate.core.network.errorBodyText
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException
import retrofit2.Response

/** Provenance of a published [ResourceSnapshot]. */
internal sealed interface SnapshotOrigin {
    data object None : SnapshotOrigin
    data class Read(val fromOwnAction: Boolean = false) : SnapshotOrigin
    data class Save(val submissionId: Long? = null, val fromOwnAction: Boolean = false) : SnapshotOrigin
}

/** Result of a monotonic [VersionedResource.load] call. */
internal sealed interface ResourceLoadResult<out T> {
    data class Loaded<T>(val data: T, val revision: String?) : ResourceLoadResult<T>
    data class Failed(val message: String) : ResourceLoadResult<Nothing>
}

/** Outcome of a revision-checked resource save. */
internal sealed interface ResourceSaveResult<out T> {
    data class Ok<T>(val data: T, val revision: String?) : ResourceSaveResult<T>
    data class Conflict<T>(val message: String, val reloaded: T?) : ResourceSaveResult<T>
    data class Failed(val message: String, val missingBaseline: Boolean = false) : ResourceSaveResult<Nothing>
}

/** Snapshot exposed by a [VersionedResource] owner. */
internal data class ResourceSnapshot<T>(
    val data: T? = null,
    val revision: String? = null,
    val origin: SnapshotOrigin = SnapshotOrigin.None,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val loadError: String? = null,
    val seq: Long = 0L
) {
    /** Writes are permitted only when a real baseline and revision from the same answer exist. */
    val hasBaseline: Boolean get() = data != null && revision != null
}

/** Checks whether a Retrofit [HttpException] is specifically HTTP 409 `SETTINGS_CHANGED`. */
internal fun isSettingsChangedConflict(err: Throwable): Boolean {
    val http = err as? HttpException ?: return false
    if (http.code() != 409) return false
    val raw = http.errorBodyText() ?: return false
    val code = runCatchingNonFatal {
        ApiClientFactory.json.parseToJsonElement(raw).jsonObject["code"]?.jsonPrimitive?.content
    }.getOrNull()
    return code == "SETTINGS_CHANGED"
}

/**
 * Single owner per (gate, resource) for `/login`, `/prefs`, or `/settings`.
 *
 * Holds the latest authoritative `{ data, revision, origin }` (always from the same server answer),
 * enforces monotonic read ordering (replaced reads wait for the newest running read's result),
 * requires callers to pass the `basedOn` revision of the values their request was built from,
 * refuses to send when the owner has a newer revision than `basedOn`, serializes saves (one at a time),
 * reloads once on 409 `SETTINGS_CHANGED`, and drops cross-session answers after [reset].
 */
internal class VersionedResource<T>(private val revisionOf: (T) -> String?) {
    private val _state = MutableStateFlow(ResourceSnapshot<T>())
    val state: StateFlow<ResourceSnapshot<T>> = _state.asStateFlow()

    private var readSeq = 0L
    private var generation = 0L
    private var loadWaiter: CompletableDeferred<ResourceLoadResult<T>>? = null
    private var lastReadFailure: String? = null

    /** Generation token incremented on every [reset]; used by callers to drop cross-session answers. */
    val currentGeneration: Long get() = generation

    /** Returns true if [expectedGeneration] still matches the current session generation. */
    fun isCurrentGeneration(expectedGeneration: Long): Boolean = expectedGeneration == generation

    /**
     * Verifies [basedOn] matches the owner's current committed revision without exposing that
     * revision to callers building requests. Returns null when ready, or a user-facing message.
     */
    fun checkBasedOn(basedOn: String?): String? {
        val cur = _state.value
        if (cur.data == null || cur.revision == null) {
            return "Settings have not finished loading. Tap Retry first."
        }
        if (basedOn == null || basedOn != cur.revision) {
            return "Another admin changed these settings. Latest values loaded — review and save again."
        }
        return null
    }

    /**
     * Loads the resource monotonically. If another read replaces this one before it returns,
     * this call waits for the newest running read and returns that read's result. Only [reset]
     * or coroutine cancellation ends the wait early.
     */
    suspend fun load(
        fetch: suspend () -> T,
        defaultError: String = "Could not reload settings.",
        fromOwnAction: Boolean = false
    ): ResourceLoadResult<T> {
        val seq = ++readSeq
        val gen = generation
        val waiter = loadWaiter ?: CompletableDeferred<ResourceLoadResult<T>>().also { loadWaiter = it }
        lastReadFailure = null
        _state.value = _state.value.copy(loading = true, loadError = null)
        return try {
            val loaded = fetch()
            if (gen != generation || seq != readSeq) {
                return awaitLatestLoadResult(gen)
            }
            val rev = revisionOf(loaded)
            val result = ResourceLoadResult.Loaded(loaded, rev)
            _state.value = _state.value.copy(
                data = loaded,
                revision = rev,
                origin = SnapshotOrigin.Read(fromOwnAction = fromOwnAction),
                loading = false,
                loadError = null,
                seq = _state.value.seq + 1L
            )
            lastReadFailure = null
            loadWaiter = null
            waiter.complete(result)
            result
        } catch (ce: CancellationException) {
            if (seq == readSeq && gen == generation) {
                val cancelMsg = "Request cancelled."
                lastReadFailure = cancelMsg
                _state.value = _state.value.copy(loading = false)
                loadWaiter = null
                waiter.complete(ResourceLoadResult.Failed(cancelMsg))
            }
            throw ce
        } catch (err: Throwable) {
            if (gen != generation || seq != readSeq) {
                return awaitLatestLoadResult(gen)
            }
            val msg = ApiClientFactory.parseErrorMessage(err, defaultError)
            val result = ResourceLoadResult.Failed(msg)
            lastReadFailure = msg
            _state.value = _state.value.copy(loading = false, loadError = msg)
            loadWaiter = null
            waiter.complete(result)
            result
        }
    }

    private suspend fun awaitLatestLoadResult(gen: Long): ResourceLoadResult<T> {
        while (true) {
            if (gen != generation) {
                return ResourceLoadResult.Failed("Session changed while loading.")
            }
            val active = loadWaiter
            if (active == null) {
                val cur = _state.value
                val err = lastReadFailure ?: cur.loadError
                val data = cur.data
                return when {
                    err != null -> ResourceLoadResult.Failed(err)
                    data != null -> ResourceLoadResult.Loaded(data, cur.revision)
                    else -> ResourceLoadResult.Failed("Reload interrupted — tap Retry.")
                }
            }
            val awaited = active.await()
            if (loadWaiter == null) {
                return if (gen != generation) {
                    ResourceLoadResult.Failed("Session changed while loading.")
                } else {
                    awaited
                }
            }
        }
    }

    /** Adopts a committed save answer immediately and voids any older in-flight GET. */
    fun adoptSaveAnswer(
        data: T,
        revision: String? = revisionOf(data),
        submissionId: Long? = null,
        fromOwnAction: Boolean = false
    ) {
        readSeq += 1L
        _state.value = _state.value.copy(
            data = data,
            revision = revision,
            origin = SnapshotOrigin.Save(submissionId, fromOwnAction = fromOwnAction),
            loading = false,
            loadError = null,
            seq = _state.value.seq + 1L
        )
        lastReadFailure = null
        val pendingWaiter = loadWaiter
        loadWaiter = null
        pendingWaiter?.complete(ResourceLoadResult.Loaded(data, revision))
    }

    /**
     * Runs one revision-checked save at a time.
     *
     * [basedOn] is **required** and must come from the snapshot the form displayed when the user
     * built the request — never from the owner at call time. If the owner already holds a newer
     * revision than [basedOn], nothing is sent and [ResourceSaveResult.Conflict] is returned with
     * the owner's current data so the form can reconcile.
     */
    suspend fun save(
        basedOn: String?,
        write: suspend (expectedRevision: String) -> T,
        fetch: suspend () -> T,
        submissionId: Long? = null,
        defaultError: String = "Save failed."
    ): ResourceSaveResult<T> {
        val cur = _state.value
        val ownerRev = cur.revision
        if (cur.data == null || ownerRev == null) {
            return ResourceSaveResult.Failed(
                message = "Settings have not finished loading. Tap Retry first.",
                missingBaseline = true
            )
        }
        if (basedOn == null || basedOn != ownerRev) {
            return ResourceSaveResult.Conflict(
                message = "Another admin changed these settings. Latest values loaded — review and save again.",
                reloaded = cur.data
            )
        }
        if (cur.saving) {
            return ResourceSaveResult.Failed("A save is already in progress.")
        }
        val gen = generation
        _state.value = cur.copy(saving = true)
        return try {
            val answer = write(basedOn)
            if (gen != generation) {
                return ResourceSaveResult.Failed("Session changed while saving.")
            }
            val newRev = revisionOf(answer)
            adoptSaveAnswer(answer, newRev, submissionId)
            ResourceSaveResult.Ok(answer, newRev)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            if (gen != generation) {
                return ResourceSaveResult.Failed("Session changed while saving.")
            }
            if (isSettingsChangedConflict(err)) {
                val msg = ApiClientFactory.parseErrorMessage(
                    err,
                    "Another admin changed these settings. Reloaded the latest values."
                )
                val reloaded = (load(fetch) as? ResourceLoadResult.Loaded)?.data
                ResourceSaveResult.Conflict(msg, reloaded)
            } else {
                ResourceSaveResult.Failed(ApiClientFactory.parseErrorMessage(err, defaultError))
            }
        } finally {
            if (gen == generation) {
                _state.value = _state.value.copy(saving = false)
            }
        }
    }

    /** Voids any older in-flight GET started before a mutation completed. */
    fun voidPendingReads() {
        readSeq += 1L
        val cur = _state.value
        if (cur.loading) {
            _state.value = cur.copy(loading = false)
        }
        val pendingWaiter = loadWaiter
        loadWaiter = null
        if (pendingWaiter != null) {
            val curData = cur.data
            pendingWaiter.complete(
                if (curData != null) {
                    ResourceLoadResult.Loaded(curData, cur.revision)
                } else {
                    ResourceLoadResult.Failed("Reload interrupted — tap Retry.")
                }
            )
        }
    }

    /** Marks or clears the single-flight saving flag for custom mutation flows like `/settings`. */
    internal fun tryBeginSave(): Boolean {
        if (_state.value.saving) return false
        _state.value = _state.value.copy(saving = true)
        return true
    }

    internal fun endSave() {
        if (_state.value.saving) {
            _state.value = _state.value.copy(saving = false)
        }
    }

    /** Resets state and voids any in-flight reads and writes when the session ends or changes. */
    fun reset() {
        readSeq += 1L
        generation += 1L
        lastReadFailure = null
        val pendingWaiter = loadWaiter
        loadWaiter = null
        _state.value = ResourceSnapshot()
        pendingWaiter?.complete(ResourceLoadResult.Failed("Session changed while loading."))
    }
}

/**
 * Single shared per-gate holder for `/login`, `/prefs`, and `/settings`.
 *
 * All screens and ViewModels for a gate share this instance via [GateResourcesRegistry.forGate]
 * so revisions, monotonic read ordering, and single-flight save locks are never duplicated.
 * Only this file calls `api.updateGateLogin`, `api.updatePrefs`, and `api.saveSettings`.
 */
internal class GateResources(val gatePhone: String) {
    val login = VersionedResource<GateLoginDto>(revisionOf = { it.revision })
    val prefs = VersionedResource<GatePrefsDto>(revisionOf = { it.revision })
    val settings = VersionedResource<SettingsReply>(revisionOf = { it.revision })

    suspend fun loadLogin(api: DoorkingApi): ResourceLoadResult<GateLoginDto> =
        login.load(fetch = { api.getGateLogin(gatePhone) }, defaultError = "Could not reload connection settings.")

    suspend fun saveLogin(api: DoorkingApi, request: GateLoginUpdateRequest): Response<JsonObject> =
        api.updateGateLogin(gatePhone, request)

    /**
     * Single owner path for `POST /bridges` with `assign = true`.
     * Enforces `basedOn`, serializes with `/login` saves, voids pending reads on success,
     * and reloads `/login` once on HTTP 409 `SETTINGS_CHANGED`.
     */
    suspend fun registerBridgeAssigned(
        api: DoorkingApi,
        deviceId: String?,
        name: String?,
        claimCode: String?,
        basedOn: String?,
        defaultError: String = "Could not claim and assign bridge.",
        submissionId: Long? = null
    ): ResourceSaveResult<BridgeReply> {
        login.checkBasedOn(basedOn)?.let { msg ->
            return if (!login.state.value.hasBaseline) {
                ResourceSaveResult.Failed(msg, missingBaseline = true)
            } else {
                ResourceSaveResult.Conflict(msg, null)
            }
        }
        if (!login.tryBeginSave()) {
            return ResourceSaveResult.Failed("A save is already in progress.")
        }
        val gen = login.currentGeneration
        return try {
            val reply = api.registerBridge(
                gatePhone,
                BridgeRegisterRequest(
                    deviceId = deviceId,
                    name = name,
                    claimCode = claimCode,
                    assign = true,
                    expectedRevision = basedOn
                )
            )
            if (!login.isCurrentGeneration(gen)) {
                return ResourceSaveResult.Failed("Session changed while saving.")
            }
            val replyLogin = reply.login
            if (replyLogin != null) {
                login.adoptSaveAnswer(
                    data = replyLogin,
                    revision = replyLogin.revision,
                    submissionId = submissionId,
                    fromOwnAction = true
                )
            } else {
                login.voidPendingReads()
            }
            ResourceSaveResult.Ok(reply, reply.revision)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            if (!login.isCurrentGeneration(gen)) {
                return ResourceSaveResult.Failed("Session changed while saving.")
            }
            if (isSettingsChangedConflict(err)) {
                loadLogin(api)
                return ResourceSaveResult.Conflict(
                    message = "Connection settings changed. Review them and try again.",
                    reloaded = null
                )
            }
            ResourceSaveResult.Failed(ApiClientFactory.parseErrorMessage(err, defaultError))
        } finally {
            if (login.isCurrentGeneration(gen)) {
                login.endSave()
            }
        }
    }

    suspend fun loadPrefs(api: DoorkingApi): ResourceLoadResult<GatePrefsDto> =
        prefs.load(fetch = { api.getPrefs(gatePhone) }, defaultError = "Could not reload gate preferences.")

    suspend fun savePrefs(
        api: DoorkingApi,
        basedOn: String?,
        buildPatch: (expectedRevision: String) -> JsonObject,
        submissionId: Long? = null,
        defaultError: String = "Save failed."
    ): ResourceSaveResult<GatePrefsDto> = prefs.save(
        basedOn = basedOn,
        write = { expectedRev -> api.updatePrefs(gatePhone, buildPatch(expectedRev)) },
        fetch = { api.getPrefs(gatePhone) },
        submissionId = submissionId,
        defaultError = defaultError
    )

    suspend fun loadSettings(api: DoorkingApi): ResourceLoadResult<SettingsReply> =
        settings.load(fetch = { api.getSettings(gatePhone) }, defaultError = "Could not reload board settings.")

    /**
     * Serialized, revision-checked `/settings` save returning [ResourceSaveResult].
     *
     * On success with a new revision, overlays submitted non-secret values onto the current
     * [SettingsReply] fields only while the owner still holds [basedOn]; if a different revision
     * loaded mid-save, the newer snapshot is kept intact so reconciliation never runs against
     * stale pre-PUT relay metadata.
     * On `basedOn` mismatch or HTTP 409 `SETTINGS_CHANGED`, returns [ResourceSaveResult.Conflict]
     * with the latest snapshot (reloaded once on 409).
     */
    suspend fun saveSettings(
        api: DoorkingApi,
        basedOn: String?,
        payload: Map<String, String>,
        submissionId: Long? = null,
        defaultError: String = "Could not save board settings."
    ): ResourceSaveResult<SettingsSaveReply> {
        val cur = settings.state.value
        val curData = cur.data
        val ownerRev = cur.revision
        if (curData == null || ownerRev == null) {
            return ResourceSaveResult.Failed(
                message = "Settings have not finished loading. Tap Retry first.",
                missingBaseline = true
            )
        }
        if (basedOn == null || basedOn != ownerRev) {
            return ResourceSaveResult.Conflict(
                message = "Another admin changed these settings. Latest values loaded — review and save again.",
                reloaded = null
            )
        }
        if (!settings.tryBeginSave()) {
            return ResourceSaveResult.Failed("A save is already in progress.")
        }
        val gen = settings.currentGeneration
        return try {
            val reply = api.saveSettings(gatePhone, payload)
            if (!settings.isCurrentGeneration(gen)) {
                return ResourceSaveResult.Failed("Session changed while saving.")
            }
            val nextRev = reply.revision
            val latest = settings.state.value
            val latestData = latest.data?.takeIf { latest.revision == basedOn }
            if (nextRev != null && latestData != null) {
                val mergedFields = latestData.fields.map { row ->
                    val submitted = payload[row.key]
                    if (!row.secret && submitted != null) row.copy(value = submitted) else row
                }
                settings.adoptSaveAnswer(
                    data = latestData.copy(fields = mergedFields, revision = nextRev),
                    revision = nextRev,
                    submissionId = submissionId
                )
            } else {
                // No new revision, or a GET already loaded a different one: keep the owner's snapshot.
                settings.voidPendingReads()
            }
            ResourceSaveResult.Ok(reply, nextRev)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            if (!settings.isCurrentGeneration(gen)) {
                return ResourceSaveResult.Failed("Session changed while saving.")
            }
            if (isSettingsChangedConflict(err)) {
                val prefsReload = loadPrefs(api)
                if (prefsReload !is ResourceLoadResult.Loaded) {
                    return ResourceSaveResult.Conflict(
                        message = "Another admin changed these settings. Reload failed — tap Retry.",
                        reloaded = null
                    )
                }
                val reloaded = loadSettings(api)
                if (reloaded is ResourceLoadResult.Loaded) {
                    return ResourceSaveResult.Conflict(
                        message = "Another admin changed these settings. Reloaded the latest values.",
                        reloaded = null
                    )
                }
                return ResourceSaveResult.Conflict(
                    message = "Another admin changed these settings. Reload failed — tap Retry.",
                    reloaded = null
                )
            }
            ResourceSaveResult.Failed(ApiClientFactory.parseErrorMessage(err, defaultError))
        } finally {
            if (settings.isCurrentGeneration(gen)) {
                settings.endSave()
            }
        }
    }

    fun reset() {
        login.reset()
        prefs.reset()
        settings.reset()
    }
}

/** Identifies the active server + authenticated session for [GateResourcesRegistry]. */
private data class GateSessionScope(val serverUrl: String, val sessionToken: String?)

/**
 * Registry providing one shared [GateResources] instance per gate phone for the active session.
 *
 * Cleared centrally whenever the session ends, signs out, switches user, or switches server URL.
 * Individual screens MUST NOT call [resetAll] or reset shared resources directly.
 */
internal object GateResourcesRegistry {
    private val gates = ConcurrentHashMap<String, GateResources>()

    @Volatile
    private var currentScope: GateSessionScope? = null

    fun forGate(gatePhone: String): GateResources = gates.computeIfAbsent(gatePhone) { GateResources(it) }

    /** Clears all cached gate resources whenever server URL or session token changes. */
    fun syncSession(serverUrl: String, sessionToken: String?) {
        val next = GateSessionScope(
            serverUrl = serverUrl.trim().trimEnd('/').lowercase(),
            sessionToken = sessionToken?.takeIf { it.isNotBlank() }
        )
        synchronized(this) {
            if (currentScope != next) {
                if (currentScope != null) {
                    resetAll()
                }
                currentScope = next
            }
        }
    }

    fun resetAll() {
        synchronized(this) {
            gates.values.forEach { it.reset() }
            gates.clear()
        }
    }
}
