package com.doorking.gate.tile

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.doorking.gate.DoorkingApp
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.R
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.ApiErrorResponse
import com.doorking.gate.core.network.BuzzRequest
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.isManualRelayRefreshOnly
import com.doorking.gate.widget.isValidRelayForFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class GateRelayTileConfig(
    val gatePhone: String,
    val gateName: String,
    val relay: Int,
    val relayName: String,
    val unitCode: String? = null,
    val systemFamily: String = GateSystemFamilies.SERIES30,
    val connType: String = GateConnTypes.DEFAULT,
)

/**
 * Persists up to 4 visible gate relays for Android Quick Settings tiles and dynamically enables
 * only the exact slots corresponding to visible relays. All SharedPreferences and PackageManager
 * IPCs execute off the main thread on [Dispatchers.IO].
 */
object GateRelayTileManager {

    const val MAX_SLOTS = 4
    private const val PREFS_NAME = "doorking_qs_tiles"
    private const val KEY_SLOTS_JSON = "slots_json"

    private val serviceClasses: List<Class<out BaseGateRelayTileService>> = listOf(
        GateRelayTile1Service::class.java,
        GateRelayTile2Service::class.java,
        GateRelayTile3Service::class.java,
        GateRelayTile4Service::class.java,
    )

    private fun loadSlotsBlocking(context: Context): List<GateRelayTileConfig> {
        val raw = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SLOTS_JSON, null)
        }.getOrNull() ?: return emptyList()
        return runCatching {
            ApiClientFactory.json.decodeFromString<List<GateRelayTileConfig>>(raw).take(MAX_SLOTS)
        }.getOrDefault(emptyList())
    }

    suspend fun loadSlots(context: Context): List<GateRelayTileConfig> = withContext(Dispatchers.IO) {
        loadSlotsBlocking(context)
    }

    suspend fun getSlot(context: Context, slotIndex: Int): GateRelayTileConfig? = withContext(Dispatchers.IO) {
        loadSlotsBlocking(context).getOrNull(slotIndex)
    }

    internal data class TileSyncPlan(
        val nextSlots: List<GateRelayTileConfig>,
        val enabledBySlot: List<Boolean>,
    )

    internal fun computeSyncPlan(
        relays: List<GateRelayTileConfig>,
        allowClear: Boolean = false,
    ): TileSyncPlan? {
        val clamped = relays
            .filter { isValidRelayForFamily(it.relay, it.systemFamily) }
            .take(MAX_SLOTS)
        if (clamped.isEmpty() && !allowClear) return null
        val enabledBySlot = List(MAX_SLOTS) { index ->
            // Slot 0 stays enabled so Android SystemUI never hides/orphans an added tile across updates or sign-out.
            index == 0 || index < clamped.size
        }
        return TileSyncPlan(
            nextSlots = clamped,
            enabledBySlot = enabledBySlot,
        )
    }

    suspend fun reconcileSavedSlots(context: Context) {
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val saved = loadSlotsBlocking(appCtx)
            val pm = runCatching { appCtx.packageManager }.getOrNull() ?: return@withContext
            for (index in saved.indices) {
                val component = ComponentName(appCtx, serviceClasses[index])
                runCatching {
                    if (pm.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                        pm.setComponentEnabledSetting(
                            component,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                }
                runCatching { TileService.requestListeningState(appCtx, component) }
            }
            if (saved.isEmpty()) {
                val slot0 = ComponentName(appCtx, serviceClasses[0])
                val slot0State = runCatching { pm.getComponentEnabledSetting(slot0) }
                    .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                if (slot0State != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                    slot0State != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                ) {
                    runCatching { TileService.requestListeningState(appCtx, slot0) }
                }
            }
        }
    }

    suspend fun syncVisibleRelays(
        context: Context,
        relays: List<GateRelayTileConfig>,
        allowClear: Boolean = false,
    ) {
        withContext(Dispatchers.IO) {
            val plan = computeSyncPlan(relays, allowClear) ?: return@withContext
            val appCtx = context.applicationContext
            val clamped = plan.nextSlots
            val previousSlots = loadSlotsBlocking(appCtx)
            val encoded = ApiClientFactory.json.encodeToString(clamped)
            runCatching {
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                if (prefs.getString(KEY_SLOTS_JSON, null) != encoded) {
                    prefs.edit().putString(KEY_SLOTS_JSON, encoded).apply()
                }
            }
            val pm = runCatching { appCtx.packageManager }.getOrNull() ?: return@withContext
            for (index in 0 until MAX_SLOTS) {
                val component = ComponentName(appCtx, serviceClasses[index])
                val enabled = plan.enabledBySlot[index]
                val desiredState = if (enabled) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                val prevSlot = previousSlots.getOrNull(index)
                val nextSlot = clamped.getOrNull(index)
                val stateChanged = runCatching {
                    val currentState = pm.getComponentEnabledSetting(component)
                    if (currentState != desiredState) {
                        pm.setComponentEnabledSetting(
                            component,
                            desiredState,
                            PackageManager.DONT_KILL_APP,
                        )
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)

                if (enabled && (stateChanged || prevSlot != nextSlot || allowClear)) {
                    runCatching { TileService.requestListeningState(appCtx, component) }
                }
            }
        }
    }

    suspend fun clearAll(context: Context) {
        syncVisibleRelays(context, emptyList(), allowClear = true)
    }

    suspend fun clearGate(context: Context, gatePhone: String) {
        val remaining = loadSlots(context).filterNot { it.gatePhone == gatePhone }
        syncVisibleRelays(context, remaining, allowClear = true)
    }

    suspend fun requestAddTile(
        context: Context,
        slotIndex: Int,
        onResult: ((Int) -> Unit)? = null,
    ): Boolean {
        val appCtx = context.applicationContext
        val cls = serviceClasses.getOrNull(slotIndex) ?: return false
        val component = ComponentName(appCtx, cls)
        val cfg = withContext(Dispatchers.IO) {
            val slot = loadSlotsBlocking(appCtx).getOrNull(slotIndex) ?: return@withContext null
            runCatching {
                val pm = appCtx.packageManager
                if (pm.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                    pm.setComponentEnabledSetting(
                        component,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }
            runCatching { TileService.requestListeningState(appCtx, component) }
            slot
        } ?: return false
        return runCatching {
            val sbm = appCtx.getSystemService(StatusBarManager::class.java) ?: return false
            val label = cfg.relayName.ifBlank { "Relay ${cfg.relay}" }
            val icon = Icon.createWithResource(appCtx, R.drawable.ic_widget_lock)
            sbm.requestAddTileService(
                component,
                label,
                icon,
                ContextCompat.getMainExecutor(appCtx),
            ) { resultCode ->
                if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                    runCatching { TileService.requestListeningState(appCtx, component) }
                }
                onResult?.invoke(resultCode)
            }
            true
        }.getOrDefault(false)
    }
}

abstract class BaseGateRelayTileService(private val slotIndex: Int) : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var buzzJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        if (buzzJob?.isActive == true) return
        scope.launch {
            // Pre-warm DataStore + Keystore AES-GCM decrypt on IO while the QS shade is open
            // so tapping the tile starts the HTTP buzz with 0 ms auth-store latency.
            val app = applicationContext as? DoorkingApp
            val prewarmJob = if (app != null && app.startupCrash == null) {
                launch {
                    runCatching { app.container.sessionStorage.awaitLoaded() }
                }
            } else {
                null
            }
            val cfg = GateRelayTileManager.getSlot(this@BaseGateRelayTileService, slotIndex)
            withContext(Dispatchers.Main) {
                if (buzzJob?.isActive == true) return@withContext
                val tile = qsTile ?: return@withContext
                if (cfg == null) {
                    tile.label = "DoorKing Gate"
                    tile.subtitle = "Sign in to configure"
                    tile.icon = Icon.createWithResource(this@BaseGateRelayTileService, R.drawable.ic_widget_lock)
                    tile.state = Tile.STATE_UNAVAILABLE
                    tile.updateTile()
                    return@withContext
                }
                if (isLocked && isSecure) {
                    tile.label = "Gate"
                    tile.subtitle = "Unlock to open"
                } else {
                    tile.label = cfg.relayName.ifBlank { "Relay ${cfg.relay}" }
                    val tapToActOnly = isManualRelayRefreshOnly(cfg.systemFamily, cfg.connType)
                    tile.subtitle = if (tapToActOnly) {
                        "Unknown"
                    } else {
                        cfg.gateName.ifBlank { "Tap to open" }
                    }
                }
                tile.icon = Icon.createWithResource(this@BaseGateRelayTileService, R.drawable.ic_widget_lock)
                tile.state = Tile.STATE_INACTIVE
                tile.updateTile()
            }
            prewarmJob?.join()
        }
    }

    override fun onClick() {
        super.onClick()
        if (buzzJob?.isActive == true) return
        unlockAndRun {
            val app = applicationContext as? DoorkingApp
            if (app == null || app.startupCrash != null) {
                qsTile?.let { t ->
                    t.state = Tile.STATE_INACTIVE
                    t.subtitle = "Open app"
                    t.updateTile()
                }
                return@unlockAndRun
            }
            buzzJob = scope.launch {
                val cfg = GateRelayTileManager.getSlot(this@BaseGateRelayTileService, slotIndex) ?: return@launch
                val relayLabel = cfg.relayName.ifBlank { "Relay ${cfg.relay}" }
                val stored = app.container.sessionStorage.awaitLoaded()
                if (stored.sessionToken.isNullOrBlank() || stored.serverUrl.isBlank()) {
                    withContext(Dispatchers.Main) {
                        qsTile?.let { t ->
                            t.state = Tile.STATE_INACTIVE
                            t.subtitle = if (stored.serverUrl.isBlank()) "Set server in app" else "Sign in first"
                            t.updateTile()
                        }
                    }
                    return@launch
                }
                val perfTrace = FirebaseHelper.startTrace(applicationContext, "gate_buzz_e2e")?.apply {
                    putAttribute("surface", "tile")
                }
                var traceOutcome = "error"
                val (opened, message) = try {
                    coroutineScope {
                        val uiJob = launch(Dispatchers.Main) {
                            qsTile?.let { t ->
                                t.label = relayLabel
                                t.state = Tile.STATE_ACTIVE
                                t.subtitle = "Opening…"
                                t.updateTile()
                            }
                        }
                        val result = runCatching {
                            val res = app.container.api.portalBuzz(
                                phone = cfg.gatePhone,
                                body = BuzzRequest(relay = cfg.relay, code = cfg.unitCode),
                                noInteractiveStepUp = "1",
                            )
                            if (!res.isSuccessful) {
                                FirebaseHelper.logProductEvent(
                                    context = applicationContext,
                                    eventName = "gate_buzz",
                                    params = mapOf("surface" to "tile", "result" to "error"),
                                )
                                val raw = res.errorBody()?.string().orEmpty()
                                val parsed = runCatching {
                                    ApiClientFactory.json.decodeFromString<ApiErrorResponse>(raw)
                                }.getOrNull()
                                traceOutcome = when {
                                    res.code() == 403 && parsed?.stepUp == true -> "step_up"
                                    res.code() == 409 || res.code() == 429 || res.code() == 503 -> "busy"
                                    else -> "error"
                                }
                                val errText = parsed?.error?.takeIf { it.isNotBlank() }
                                val msg = when {
                                    res.code() == 403 && parsed?.stepUp == true -> "Confirm in app"
                                    errText != null -> errText
                                    else -> "Failed (HTTP ${res.code()})"
                                }
                                false to msg
                            } else {
                                val alreadyOpen = res.body()?.alreadyOpen == true
                                traceOutcome = if (alreadyOpen) "already_open" else "opened"
                                FirebaseHelper.logProductEvent(
                                    context = applicationContext,
                                    eventName = "gate_buzz",
                                    params = mapOf(
                                        "surface" to "tile",
                                        "result" to if (alreadyOpen) "already_open" else "ok",
                                    ),
                                )
                                true to if (alreadyOpen) "Already open" else "Opened!"
                            }
                        }.getOrElse { err ->
                            if (err is CancellationException) throw err
                            traceOutcome = "error"
                            false to ApiClientFactory.parseErrorMessage(err)
                        }
                        uiJob.join()
                        result
                    }
                } finally {
                    perfTrace?.putAttribute("outcome", traceOutcome)
                    perfTrace?.stop()
                }
                withContext(Dispatchers.Main) {
                    qsTile?.let { t ->
                        t.state = if (opened) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                        t.subtitle = message.take(28)
                        t.updateTile()
                    }
                }
                delay(3_000L)
                withContext(Dispatchers.Main) {
                    qsTile?.let { t ->
                        t.state = Tile.STATE_INACTIVE
                        t.subtitle = if (isManualRelayRefreshOnly(cfg.systemFamily, cfg.connType)) {
                            "Unknown"
                        } else {
                            cfg.gateName.ifBlank { "Tap to open" }
                        }
                        t.updateTile()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

class GateRelayTile1Service : BaseGateRelayTileService(0)
class GateRelayTile2Service : BaseGateRelayTileService(1)
class GateRelayTile3Service : BaseGateRelayTileService(2)
class GateRelayTile4Service : BaseGateRelayTileService(3)
