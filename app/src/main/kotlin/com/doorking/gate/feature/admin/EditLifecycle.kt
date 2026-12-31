package com.doorking.gate.feature.admin

/** Status of the baseline reload for an edit-tracked form. */
enum class ReloadStatus {
    IDLE,
    RELOADING,
    FAILED
}

/**
 * Pure lifecycle state machine for an edits-over-saved form with optimistic concurrency revisions.
 *
 * State:
 * - [saved]: latest server-committed values keyed by field (never holds [secretKeys]).
 * - [revision]: opaque server revision returned by the last GET or successful save.
 * - [edits]: unsubmitted user changes (never holds a locked key; reverted edits drop automatically).
 * - [editBases]: the [saved] value each edit started from (detects external changes).
 * - [submitted]: edits currently in flight with a Save (or awaiting a 202 check job).
 * - [submittedBases]: original [editBases] captured at [submit] time (never renewed on failure).
 * - [submittedRevision]: the [revision] used to build the in-flight Save request.
 * - [reloadStatus]: [ReloadStatus.IDLE] / [ReloadStatus.RELOADING] / [ReloadStatus.FAILED].
 * - [reloadError]: user-facing error from the most recent failed reload, if any.
 * - [lockedKeys]: keys that cannot currently be edited (their edits are dropped immediately).
 * - [secretKeys]: keys with no visible saved value (cleared on save, ended when [revision] changes).
 * - [droppedByExternalChange]: keys whose unsubmitted edit ended because another admin changed them.
 */
data class EditLifecycleState<K, V>(
    val saved: Map<K, V> = emptyMap(),
    val revision: String? = null,
    val edits: Map<K, V> = emptyMap(),
    val editBases: Map<K, V?> = emptyMap(),
    val submitted: Map<K, V> = emptyMap(),
    val submittedBases: Map<K, V?> = emptyMap(),
    val submittedRevision: String? = null,
    val reloadStatus: ReloadStatus = ReloadStatus.IDLE,
    val reloadError: String? = null,
    val lockedKeys: Set<K> = emptySet(),
    val secretKeys: Set<K> = emptySet(),
    val droppedByExternalChange: Set<K> = emptySet(),
    val droppedByLock: Set<K> = emptySet()
) {
    /** True while a save request (or its 202 check job) is in flight for this resource. */
    val saving: Boolean get() = submitted.isNotEmpty()

    /** one save at a time per resource; stale saves are refused by the server via [revision]. */
    val canSave: Boolean get() = !saving

    /** Effective value shown to the user: unsubmitted edit -> submitted edit -> latest saved value. */
    fun effectiveValue(key: K): V? = when (key) {
        in edits -> edits[key]
        in submitted -> submitted[key]
        else -> saved[key]
    }

    /**
     * Records a user edit; drops the override when restored to [saved] (unless in flight or a secret).
     * Preserves the original saved baseline value when modifying an already-edited key.
     */
    fun edit(key: K, value: V): EditLifecycleState<K, V> {
        if (key in lockedKeys) return this
        val isBlankSecret = key in secretKeys && value is String && value.isEmpty()
        val shouldRevert = isBlankSecret || (key !in secretKeys && key !in submitted && saved[key] == value)
        if (shouldRevert) {
            return copy(
                edits = edits - key,
                editBases = editBases - key,
                droppedByExternalChange = droppedByExternalChange - key
            )
        }
        val base = when {
            key in editBases -> editBases[key]
            key in submittedBases -> submittedBases[key]
            else -> saved[key]
        }
        return copy(
            edits = edits + (key to value),
            editBases = editBases + (key to base),
            droppedByExternalChange = droppedByExternalChange - key
        )
    }

    /** Drops edits for keys that are hidden (for example after changing connection type). */
    fun dropKeys(keys: Set<K>): EditLifecycleState<K, V> = copy(
        edits = edits - keys,
        editBases = editBases - keys
    )

    /**
     * Moves [keys] (default: all current [edits]) into [submitted] and returns the next state
     * paired with the exact submitted snapshot to send.
     * refuses overlapping submissions while [saving] is true.
     * preserves original [editBases] in [submittedBases] so [saveFailed] never renews them.
     */
    fun submit(keys: Set<K> = edits.keys): Pair<EditLifecycleState<K, V>, Map<K, V>> {
        if (saving) return this to emptyMap()
        val snapshot = edits.filterKeys { it in keys && it !in lockedKeys }
        if (snapshot.isEmpty()) return this to emptyMap()
        val capturedBases = snapshot.keys.associateWith { key -> editBases[key] }
        return copy(
            edits = edits - snapshot.keys,
            editBases = editBases - snapshot.keys,
            submitted = snapshot,
            submittedBases = capturedBases,
            submittedRevision = revision
        ) to snapshot
    }

    /**
     * Confirms [confirmedKeys] as saved: adopts [answer] (excluding [secretKeys]) and [newRevision],
     * removes [confirmedKeys] from [submitted], and preserves newer edits in [edits] that still differ
     * from the adopted baseline.
     *
     * For [secretKeys]: never stored in [saved]; cleared from [submitted] when confirmed.
     */
    fun saveOk(
        answer: Map<K, V> = emptyMap(),
        confirmedKeys: Set<K> = submitted.keys,
        newRevision: String? = null
    ): EditLifecycleState<K, V> {
        if (!saving) return this
        val adopted = buildMap<K, V> {
            putAll(saved)
            confirmedKeys.forEach { key ->
                if (key in secretKeys) return@forEach
                if (key in answer) {
                    put(key, answer.getValue(key))
                } else if (key in submitted) {
                    put(key, submitted.getValue(key))
                }
            }
            answer.forEach { (key, value) ->
                if (key !in secretKeys) put(key, value)
            }
        }
        val nextSubmitted = submitted - confirmedKeys
        val nextSubmittedBases = submittedBases - confirmedKeys
        val nextEdits = edits.filter { (key, value) ->
            if (key in lockedKeys) return@filter false
            if (key in secretKeys || key in nextSubmitted) return@filter true
            adopted[key] != value
        }
        val nextBases = buildMap<K, V?> {
            nextEdits.keys.forEach { key ->
                put(key, adopted[key])
            }
        }
        return copy(
            saved = adopted,
            revision = newRevision ?: revision,
            edits = nextEdits,
            editBases = nextBases,
            submitted = nextSubmitted,
            submittedBases = nextSubmittedBases,
            // Our own partial 202 commit advances revision for the remaining submitted keys.
            submittedRevision = if (nextSubmitted.isEmpty()) null else (newRevision ?: submittedRevision)
        )
    }

    /**
     * Moves [failedKeys] (default: all [submitted]) back into [edits] using their
     * **original** [submittedBases] — never renewing starting values against a newer reload.
     * Reconciles restored keys against the current [saved] / [revision] / [lockedKeys],
     * and prunes any non-secret edit that was typed back equal to [saved] during the failed save.
     */
    fun saveFailed(failedKeys: Set<K> = submitted.keys): EditLifecycleState<K, V> {
        val restored = edits.toMutableMap()
        val nextBases = editBases.toMutableMap()
        val dropped = mutableSetOf<K>()
        val droppedLock = mutableSetOf<K>()
        val nextSubmitted = submitted - failedKeys
        val nextSubmittedBases = submittedBases - failedKeys
        val revisionChanged = revision != null && submittedRevision != null && revision != submittedRevision

        failedKeys.forEach { key ->
            if (key !in submitted) return@forEach
            val originalBase = submittedBases[key]
            if (key in edits) {
                val newerValue = edits.getValue(key)
                when {
                    key in lockedKeys -> {
                        restored.remove(key)
                        nextBases.remove(key)
                        droppedLock += key
                    }

                    key in secretKeys -> {
                        if (revisionChanged) {
                            restored.remove(key)
                            nextBases.remove(key)
                            dropped += key
                        } else {
                            nextBases[key] = null
                        }
                    }

                    newerValue == saved[key] -> {
                        restored.remove(key)
                        nextBases.remove(key)
                    }

                    key in submittedBases && originalBase != saved[key] -> {
                        restored.remove(key)
                        nextBases.remove(key)
                        dropped += key
                    }

                    else -> nextBases[key] = originalBase
                }
                return@forEach
            }
            if (key in lockedKeys) {
                droppedLock += key
                return@forEach
            }
            val value = submitted.getValue(key)
            when {
                key in secretKeys -> {
                    if (revisionChanged) {
                        dropped += key
                    } else {
                        restored[key] = value
                        nextBases[key] = null
                    }
                }

                value == saved[key] -> Unit

                key in submittedBases && originalBase != saved[key] -> {
                    dropped += key
                }

                else -> {
                    restored[key] = value
                    nextBases[key] = originalBase
                }
            }
        }

        // Prune any non-secret edit that was typed back equal to saved while saving.
        val prunedKeys = restored.entries
            .filter { (key, value) -> key !in secretKeys && key !in nextSubmitted && value == saved[key] }
            .map { it.key }
        prunedKeys.forEach { key ->
            restored.remove(key)
            nextBases.remove(key)
        }

        return copy(
            edits = restored,
            editBases = nextBases,
            submitted = nextSubmitted,
            submittedBases = nextSubmittedBases,
            submittedRevision = if (nextSubmitted.isEmpty()) null else submittedRevision,
            droppedByExternalChange = droppedByExternalChange + dropped,
            droppedByLock = droppedByLock + droppedLock
        )
    }

    /** Marks a baseline reload as running. */
    fun startReload(): EditLifecycleState<K, V> = copy(reloadStatus = ReloadStatus.RELOADING)

    /**
     * Replaces [saved], [revision], and [lockedKeys] after a successful reload:
     * - locked/hidden keys drop
     * - secret edits drop when [revision] changed
     * - non-secret edits drop silently when equal to [newSaved]
     * - non-secret edits drop with [droppedByExternalChange] when their base saved value changed
     */
    fun reloaded(
        newSaved: Map<K, V>,
        newLockedKeys: Set<K> = emptySet(),
        newRevision: String? = null,
        newSecretKeys: Set<K> = secretKeys
    ): EditLifecycleState<K, V> {
        val cleanSaved = if (newSecretKeys.isEmpty()) newSaved else newSaved - newSecretKeys
        val revisionChanged = newRevision != null && revision != null && newRevision != revision
        val dropped = mutableSetOf<K>()
        val droppedLock = mutableSetOf<K>()
        val nextEdits = mutableMapOf<K, V>()
        val nextBases = mutableMapOf<K, V?>()
        edits.forEach { (key, value) ->
            when {
                key in newLockedKeys -> droppedLock += key

                key in newSecretKeys -> {
                    if (revisionChanged) {
                        dropped += key
                    } else {
                        nextEdits[key] = value
                        nextBases[key] = null
                    }
                }

                value == cleanSaved[key] -> Unit

                key in editBases && editBases[key] != cleanSaved[key] -> {
                    dropped += key
                }

                else -> {
                    nextEdits[key] = value
                    nextBases[key] = cleanSaved[key]
                }
            }
        }
        return copy(
            saved = cleanSaved,
            revision = newRevision ?: revision,
            edits = nextEdits,
            editBases = nextBases,
            lockedKeys = newLockedKeys,
            secretKeys = newSecretKeys,
            reloadStatus = ReloadStatus.IDLE,
            reloadError = null,
            droppedByExternalChange = droppedByExternalChange + dropped,
            droppedByLock = droppedByLock + droppedLock
        )
    }

    /** Records a failed reload, keeping the last good data and surfacing [error] with Retry. */
    fun reloadFailed(error: String): EditLifecycleState<K, V> = copy(
        reloadStatus = ReloadStatus.FAILED,
        reloadError = error
    )

    /** Clears and returns the external-change dropped keys so notices fire once per event. */
    fun consumeDroppedNotice(): Pair<EditLifecycleState<K, V>, Set<K>> =
        copy(droppedByExternalChange = emptySet()) to droppedByExternalChange

    /** Clears and returns keys dropped because a field became locked/hidden. */
    fun consumeDroppedLockNotice(): Pair<EditLifecycleState<K, V>, Set<K>> =
        copy(droppedByLock = emptySet()) to droppedByLock

    /** Updates locked keys and drops any unsubmitted edits for them immediately. */
    fun lockFields(newLockedKeys: Set<K>): EditLifecycleState<K, V> {
        val newlyDropped = edits.keys.intersect(newLockedKeys)
        return copy(
            lockedKeys = newLockedKeys,
            edits = edits - newLockedKeys,
            editBases = editBases - newLockedKeys,
            droppedByLock = droppedByLock + newlyDropped
        )
    }
}

/**
 * Formats a user-facing notice for edits cleared after a foreign change.
 * Secrets end on every foreign change, so they never claim someone changed the password.
 */
internal fun <K> formatDroppedEditsNotice(droppedKeys: Set<K>, secretKeys: Set<K>, nonSecretMessage: String): String? {
    if (droppedKeys.isEmpty()) return null
    val hasSecret = droppedKeys.any { it in secretKeys }
    val hasNonSecret = droppedKeys.any { it !in secretKeys }
    return buildList {
        if (hasNonSecret) add(nonSecretMessage)
        if (hasSecret) add("Settings changed elsewhere. Enter the password again.")
    }.joinToString(" ")
}

/** All editable fields in the Gate Connection form, owned by a single [EditLifecycleState]. */
internal enum class GateLoginField {
    CONN_TYPE,
    MASTER_CODE,
    DKS_USER,
    DKS_PASSWORD,
    DKS_PHONE,
    NET_HOST,
    NET_PORT,
    SERIAL_DEVICE,
    SERIAL_BAUD,
    BRIDGE_DEVICE,
    BOARD_MODEL,
    BOARD_REVISION,
    MEM_PLUS,
    DK_CLOUD_ENABLED,
    DK_CLOUD_ENTRY_SYSTEM_ID
}
