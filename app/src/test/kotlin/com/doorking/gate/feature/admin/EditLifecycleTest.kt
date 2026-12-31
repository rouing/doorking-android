package com.doorking.gate.feature.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exhaustive matrix test over [EditLifecycleState] event orderings:
 * [edit A, submit (including overlapping submit), other admin changes B, other admin changes A,
 *  reload ok, reload fails, saveOk, saveFailed, edit A again (including typing old value back)].
 */
class EditLifecycleTest {

    private sealed interface Event {
        data class EditA(val value: String) : Event
        data object Submit : Event
        data class OtherChangesB(val value: String) : Event
        data class OtherChangesA(val value: String) : Event
        data object ReloadOk : Event
        data object ReloadFail : Event
        data object SaveOk : Event
        data object SaveFailed : Event
    }

    @Test
    fun matrixChecksRound7C1ThroughC6Invariants() {
        val coreEvents = listOf<Event>(
            Event.EditA("a1"),
            Event.EditA("a0"),
            Event.Submit,
            Event.OtherChangesB("b_other"),
            Event.OtherChangesA("a_other"),
            Event.ReloadOk,
            Event.ReloadFail,
            Event.SaveOk,
            Event.SaveFailed
        )

        var sequencesChecked = 0
        var overlappingAttempts = 0

        fun explore(
            remaining: Int,
            state: EditLifecycleState<String, String>,
            server: Map<String, String>,
            serverRev: String,
            inFlightSnapshot: Map<String, String>?,
            confirmedA: String?,
            seq: List<Event>
        ) {
            // Untouched fields ("B" and "C") are never in a pending request.
            val req = state.edits
            assertFalse("Untouched B in request for $seq", "B" in req)
            assertFalse("Untouched C in request for $seq", "C" in req)

            // A confirmed edit never reappears in a later request unless edited again.
            if (confirmedA != null && "A" !in state.edits) {
                assertFalse("Confirmed A reappeared in request for $seq: $req", "A" in req)
            }

            // One save at a time; overlapping submit is rejected.
            if (inFlightSnapshot != null) {
                assertTrue("Expected saving=true while in flight for $seq", state.saving)
                assertFalse("Expected canSave=false while in flight for $seq", state.canSave)
                val (afterOverlap, snap) = state.submit()
                assertTrue("Overlapping submit must return empty snapshot for $seq", snap.isEmpty())
                assertEquals("Overlapping submit must not mutate state for $seq", state, afterOverlap)
                overlappingAttempts += 1
            }

            // Failed reload does not block Save when not saving.
            if (state.reloadStatus == ReloadStatus.FAILED && inFlightSnapshot == null) {
                assertTrue("Failed reload must not block Save for $seq", state.canSave)
            }

            if (remaining == 0) {
                sequencesChecked += 1
                return
            }

            for (ev in coreEvents) {
                val nextSeq = seq + ev
                when (ev) {
                    is Event.EditA -> {
                        val nextState = state.edit("A", ev.value)
                        // typing old value back during an in-flight save stays an edit.
                        if (inFlightSnapshot != null && "A" in inFlightSnapshot && ev.value == state.saved["A"]) {
                            assertEquals(
                                "Typing old value back during save must stay an edit for $nextSeq",
                                ev.value,
                                nextState.edits["A"]
                            )
                        }
                        explore(
                            remaining - 1,
                            nextState,
                            server,
                            serverRev,
                            inFlightSnapshot,
                            if ("A" in nextState.edits) null else confirmedA,
                            nextSeq
                        )
                    }

                    Event.Submit -> {
                        if (inFlightSnapshot != null || state.edits.isEmpty()) continue
                        val (nextState, snap) = state.submit()
                        explore(remaining - 1, nextState, server, serverRev, snap, confirmedA, nextSeq)
                    }

                    is Event.OtherChangesB -> {
                        val nextServer = server + ("B" to ev.value)
                        explore(
                            remaining - 1,
                            state,
                            nextServer,
                            "rev-b-$remaining",
                            inFlightSnapshot,
                            confirmedA,
                            nextSeq
                        )
                    }

                    is Event.OtherChangesA -> {
                        val nextServer = server + ("A" to ev.value)
                        explore(
                            remaining - 1,
                            state,
                            nextServer,
                            "rev-a-$remaining",
                            inFlightSnapshot,
                            confirmedA,
                            nextSeq
                        )
                    }

                    Event.ReloadOk -> {
                        val hadEditBase = state.editBases["A"]
                        val nextState = state.reloaded(server, newRevision = serverRev)
                        // edit whose base saved value changed under it is ended and recorded.
                        if ("A" in state.edits && hadEditBase != server["A"]) {
                            assertFalse("External change to A must drop edit for $nextSeq", "A" in nextState.edits)
                            assertTrue(
                                "External change to A must set droppedByExternalChange for $nextSeq",
                                "A" in nextState.droppedByExternalChange
                            )
                        }
                        // edit on A when only B changed survives.
                        if ("A" in state.edits && hadEditBase == server["A"] && state.edits["A"] != server["A"]) {
                            assertEquals(
                                "Edit on A must survive unrelated change to B for $nextSeq",
                                state.edits["A"],
                                nextState.edits["A"]
                            )
                        }
                        explore(
                            remaining - 1,
                            nextState,
                            server,
                            serverRev,
                            inFlightSnapshot,
                            confirmedA,
                            nextSeq
                        )
                    }

                    Event.ReloadFail -> {
                        val nextState = state.reloadFailed("Network error")
                        explore(remaining - 1, nextState, server, serverRev, inFlightSnapshot, confirmedA, nextSeq)
                    }

                    Event.SaveOk -> {
                        if (inFlightSnapshot == null) continue
                        val nextServer = server + inFlightSnapshot
                        val nextRev = "rev-save-$remaining"
                        val nextState = state.saveOk(
                            answer = inFlightSnapshot,
                            confirmedKeys = inFlightSnapshot.keys,
                            newRevision = nextRev
                        )
                        assertEquals(nextRev, nextState.revision)
                        explore(
                            remaining - 1,
                            nextState,
                            nextServer,
                            nextRev,
                            null,
                            inFlightSnapshot["A"],
                            nextSeq
                        )
                    }

                    Event.SaveFailed -> {
                        if (inFlightSnapshot == null) continue
                        val nextState = state.saveFailed(inFlightSnapshot.keys)
                        explore(remaining - 1, nextState, server, serverRev, null, confirmedA, nextSeq)
                    }
                }
            }
        }

        val initialServer = mapOf("A" to "a0", "B" to "b0", "C" to "c0")
        val initialState = EditLifecycleState(saved = initialServer, revision = "rev-0")
        explore(
            remaining = 5,
            state = initialState,
            server = initialServer,
            serverRev = "rev-0",
            inFlightSnapshot = null,
            confirmedA = null,
            seq = emptyList()
        )
        assertTrue("Expected matrix to explore many orderings, got $sequencesChecked", sequencesChecked > 500)
        assertTrue("Expected matrix to verify overlapping submit rejection", overlappingAttempts > 100)
    }

    @Test
    fun secretsNeverEnterSavedAndEndOnRevisionChange() {
        val initial = EditLifecycleState<String, String>(
            saved = mapOf("USER" to "alice"),
            revision = "r1",
            secretKeys = setOf("PASSWORD")
        )
        val edited = initial.edit("PASSWORD", "secret1")
        assertEquals("secret1", edited.edits["PASSWORD"])

        // Unrelated revision change ends secret edit.
        val afterExternalRev = edited.reloaded(
            newSaved = mapOf("USER" to "alice", "PASSWORD" to "should-be-stripped"),
            newRevision = "r2"
        )
        assertNull(afterExternalRev.saved["PASSWORD"])
        assertFalse("PASSWORD" in afterExternalRev.edits)
        assertTrue("PASSWORD" in afterExternalRev.droppedByExternalChange)

        // Saving a secret clears it from submitted and never writes it into saved.
        val (submitted, snap) = edited.submit()
        assertEquals(mapOf("PASSWORD" to "secret1"), snap)
        val afterSave = submitted.saveOk(
            answer = mapOf("USER" to "alice", "PASSWORD" to "leak-attempt"),
            confirmedKeys = snap.keys,
            newRevision = "r3"
        )
        assertFalse("PASSWORD" in afterSave.submitted)
        assertFalse("PASSWORD" in afterSave.edits)
        assertNull(afterSave.saved["PASSWORD"])
        assertEquals("r3", afterSave.revision)
    }

    @Test
    fun editRevertedToSavedDropsOverrideAndLockedFieldsDropEdits() {
        val initial = EditLifecycleState(saved = mapOf("A" to "a0", "B" to "b0"), revision = "r1")
        val edited = initial.edit("A", "a1")
        assertEquals("a1", edited.edits["A"])

        val reverted = edited.edit("A", "a0")
        assertTrue(reverted.edits.isEmpty())

        // External change to A now shows through because the reverted edit was dropped.
        val afterReload = reverted.reloaded(mapOf("A" to "a_other", "B" to "b0"), newRevision = "r2")
        assertEquals("a_other", afterReload.effectiveValue("A"))
        assertTrue(afterReload.edits.isEmpty())

        // Locking field A drops any unsubmitted edit immediately.
        val locked = edited.lockFields(setOf("A"))
        assertTrue(locked.edits.isEmpty())
        assertEquals("a0", locked.effectiveValue("A"))
        assertTrue("A" in locked.droppedByLock)
        assertTrue(locked.droppedByExternalChange.isEmpty())
    }

    @Test
    fun saveOkWithoutOpenSubmissionIsNoOp() {
        val initial = EditLifecycleState(
            saved = mapOf("A" to "a0"),
            revision = "r1"
        ).edit("A", "a1")

        val afterSaveOk = initial.saveOk(
            answer = mapOf("A" to "a2"),
            confirmedKeys = setOf("A"),
            newRevision = "r2"
        )
        assertEquals(initial, afterSaveOk)
    }

    @Test
    fun reloadedRecordsLockedDropsInDroppedByLock() {
        val initial = EditLifecycleState(
            saved = mapOf("A" to "a0", "B" to "b0"),
            revision = "r1"
        ).edit("A", "a1").edit("B", "b1")

        val reloaded = initial.reloaded(
            newSaved = mapOf("A" to "a0", "B" to "b0"),
            newLockedKeys = setOf("A"),
            newRevision = "r2"
        )
        assertNull(reloaded.edits["A"])
        assertEquals("b1", reloaded.edits["B"])
        assertTrue("A" in reloaded.droppedByLock)
        assertTrue(reloaded.droppedByExternalChange.isEmpty())
    }

    @Test
    fun blankSecretEditIsDropped() {
        val initial = EditLifecycleState(
            saved = mapOf("A" to "a0"),
            revision = "r1",
            secretKeys = setOf("SECRET")
        )
        val typed = initial.edit("SECRET", "hunter2")
        assertEquals("hunter2", typed.edits["SECRET"])

        val erased = typed.edit("SECRET", "")
        assertNull(erased.edits["SECRET"])
        assertTrue(erased.edits.isEmpty())
    }

    @Test
    fun inFlightEditKeepsSubmissionBaseAndDropsOnForeignChangeWithNotice() {
        val initial = EditLifecycleState(
            saved = mapOf("days" to "0000000"),
            revision = "r1"
        )
        // A sets Tuesday and submits.
        val (submitted, _) = initial.edit("days", "0010000").submit()

        // Foreign reload arrives while submission is open: B set Wednesday.
        val afterForeign = submitted.reloaded(
            newSaved = mapOf("days" to "0001000"),
            newRevision = "r2"
        )
        // While submission is still open, A adds Thursday on top of the submitted Tuesday.
        val withThursday = afterForeign.edit("days", "0010100")
        assertEquals("0000000", withThursday.editBases["days"])

        // Submission fails (409): A's Thursday edit was built on "0000000" != "0001000" -> dropped with notice.
        val (failed, dropped) = withThursday.saveFailed().consumeDroppedNotice()
        assertNull(failed.edits["days"])
        assertEquals("0001000", failed.effectiveValue("days"))
        assertTrue("days" in dropped)
    }

    @Test
    fun inFlightEditSurvivesOnSaveOk() {
        val initial = EditLifecycleState(
            saved = mapOf("days" to "0000000"),
            revision = "r1"
        )
        val (submitted, _) = initial.edit("days", "0010000").submit()
        val withThursday = submitted.edit("days", "0010100")

        val afterOk = withThursday.saveOk(
            answer = mapOf("days" to "0010000"),
            confirmedKeys = setOf("days"),
            newRevision = "r2"
        )
        assertEquals("0010000", afterOk.saved["days"])
        assertEquals("0010100", afterOk.edits["days"])
        assertEquals("0010000", afterOk.editBases["days"])
        assertTrue(afterOk.droppedByExternalChange.isEmpty())
    }
}
