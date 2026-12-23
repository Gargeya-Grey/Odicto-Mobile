package app.odicto.mobile

import app.odicto.mobile.dictation.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class DictationCoordinatorTest {
    private fun target(
        selection: () -> AiSelection? = { null },
        paste: (String) -> Boolean = { true },
        beginLive: () -> Boolean = { false },
        write: (String, Boolean) -> Boolean = { _, _ -> true },
        end: () -> Unit = {},
        connection: () -> Any = { Unit },
        generation: () -> Long = { 0 },
        ready: suspend () -> Boolean = { true },
    ) = object : DictationTarget {
        override val id = DictationTarget.IME
        override val identity get() = connection()
        override val selectionVersion get() = generation()
        override fun readSelection() = selection()
        override fun insert(text: String) = paste(text)
        override fun beginLive() = beginLive()
        override fun writeLive(text: String, finish: Boolean) = write(text, finish)
        override suspend fun awaitLiveReady() = ready()
        override fun endLive() = end()
    }

    @Test fun burstWaitsForOwnWriteReadbackWithoutRepeatingWrites() = runBlocking {
        val writer = LiveInsertion(AiSelection(0, 0, ""))
        var hostText = ""
        var hostCursor = 0
        var pending = ""
        val writes = mutableListOf<String>()
        DictationCoordinator.registerTarget(target(beginLive = { true }, write = { text, _ ->
            writer.update(AiSelection(hostCursor, hostCursor, ""), hostText, text) {
                pending = it; writes.add(it); true
            }
        }, ready = {
            if (!writer.ready(AiSelection(hostCursor, hostCursor, ""), hostText)) {
                yield()
                hostText = pending; hostCursor = pending.length
            }
            writer.ready(AiSelection(hostCursor, hostCursor, ""), hostText)
        }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, operationId = "burst"))
        assertTrue(DictationCoordinator.beginLive())
        for (text in listOf("H", "Hello", "Hello world")) {
            assertTrue(DictationCoordinator.awaitLiveReady(session, "burst"))
            assertTrue(DictationCoordinator.stream(session, text, "burst"))
        }
        assertTrue(DictationCoordinator.awaitLiveReady(session, "burst"))
        DictationCoordinator.process(session, "burst")
        assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "Hello world", "burst"))
        assertEquals(listOf("H", "Hello", "Hello world"), writes)
        assertEquals("Hello world", hostText)
    }

    @Test fun focusChangeWhileAwaitingReadbackRejectsThePendingWrite() = runBlocking {
        DictationCoordinator.registerTarget(target(beginLive = { true }, ready = {
            yield()
            DictationCoordinator.editorClosed()
            DictationCoordinator.editorReady()
            true
        }, write = { _, _ -> fail("Changed editor must not receive a write"); true }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, operationId = "focus"))
        assertTrue(DictationCoordinator.beginLive())
        assertFalse(DictationCoordinator.awaitLiveReady(session, "focus"))
        assertFalse(DictationCoordinator.stream(session, "late", "focus"))
    }

    @Test fun liveUpdatesUseOriginalEditorAndFinishWithoutOrdinaryPaste() {
        val writes = mutableListOf<Pair<String, Boolean>>()
        DictationCoordinator.registerTarget(target(beginLive = { true }, write = { text, finish -> writes.add(text to finish); true }, paste = { fail("Live must not paste twice"); true }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session)); assertTrue(DictationCoordinator.beginLive())
        assertTrue(DictationCoordinator.stream(session, "Hello"))
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "Hello"))
        assertEquals(listOf("Hello" to false, "Hello" to true), writes)
        assertFalse(DictationCoordinator.stream(session, "late"))
    }
    @Test fun liveFocusLossRejectsFurtherTyping() {
        DictationCoordinator.registerTarget(target(beginLive = { true }, write = { _, _ -> fail("Wrong editor"); true }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session)); assertTrue(DictationCoordinator.beginLive())
        DictationCoordinator.editorClosed(); DictationCoordinator.editorReady()
        assertFalse(DictationCoordinator.stream(session, "private"))
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.TYPING_STOPPED, DictationCoordinator.deliver(session, "private"))
    }
    @Test fun aiReplacesOnlyTheOriginalSelectionAndClearsContext() {
        val selection = AiSelection(4, 9, "hello")
        var inserted = false
        DictationCoordinator.registerTarget(target(selection = { selection }, paste = { inserted = true; true }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, true))
        assertEquals(selection, DictationCoordinator.aiSelection)
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "hi"))
        assertTrue(inserted); assertNull(DictationCoordinator.aiSelection)
    }
    @Test fun aiRejectsMovedChangedAndMovedBackSelections() {
        for (change in listOf("move", "text", "moveBack")) {
            var current = AiSelection(4, 9, "hello")
            DictationCoordinator.registerTarget(target(selection = { current }, paste = { fail("Unsafe insertion"); true }))
            val session = DictationCoordinator.editorReady()
            assertTrue(DictationCoordinator.start(session, true))
            when (change) {
                "move" -> current = AiSelection(14, 19, "hello")
                "text" -> current = AiSelection(4, 9, "world")
                else -> { DictationCoordinator.selectionUpdated(9, 9); DictationCoordinator.selectionUpdated(4, 9) }
            }
            DictationCoordinator.process(session)
            assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(session, "hi"))
            assertNull(DictationCoordinator.aiSelection)
        }
    }
    @Test fun aiCursorDraftAndUnavailableSelectionAreDistinct() {
        DictationCoordinator.registerTarget(target(selection = { null }))
        val session = DictationCoordinator.editorReady()
        assertFalse(DictationCoordinator.start(session, true))
        DictationCoordinator.registerTarget(target(selection = { AiSelection(5, 5, "") }))
        assertTrue(DictationCoordinator.start(session, true))
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "draft"))
        DictationCoordinator.registerTarget(target(selection = { fail("Raw must not read context"); null }))
        assertTrue(DictationCoordinator.start(session))
    }
    @Test fun invalidOrOversizedSelectionsAreRejected() {
        assertFalse(AiSelection(-1, -1, "").valid)
        assertFalse(AiSelection(0, 8, "partial").valid)
        assertFalse(AiSelection(0, 20_001, "a".repeat(20_001)).valid)
        assertTrue(AiSelection(5, 0, "hello").matches(AiSelection(0, 5, "hello")))
    }
    @Test fun aiCancellationAndFocusLossNeverReplaceAndReleaseContext() {
        DictationCoordinator.registerTarget(target(selection = { AiSelection(0, 5, "hello") }, paste = { fail("Stale AI insertion"); true }))
        var session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, true))
        DictationCoordinator.cancel(); assertNull(DictationCoordinator.aiSelection)
        assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(session, "late"))
        session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, true))
        DictationCoordinator.editorClosed(true); DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(session, "late"))
        assertNull(DictationCoordinator.aiSelection)
    }
    @Test fun unavailableEditorAtCommitFallsBackWithoutLosingResult() {
        DictationCoordinator.registerTarget(target(selection = { AiSelection(0, 5, "hello") }, paste = { throw IllegalStateException("Editor disconnected") }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, true))
        DictationCoordinator.process(session)
        assertEquals("the app may have written it before it went away", DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "hi"))
        assertFalse(DictationCoordinator.state.value is DictationState.SavedToHistory)
        assertNull(DictationCoordinator.aiSelection)
    }
    @Test fun anEditorThatGoesAwayBeforeTheCommitGetsNothing() {
        var gone = false
        DictationCoordinator.registerTarget(target(selection = { check(!gone); AiSelection(0, 5, "hello") }, paste = { throw AssertionError("written") }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, true))
        DictationCoordinator.process(session)
        gone = true
        assertEquals(DeliveryOutcome.REJECTED_STALE, runCatching { DictationCoordinator.deliver(session, "hi") }.getOrNull())
    }
    @Test fun acceptedDeliveryIsNotConfirmedOrSaved() {
        DictationCoordinator.registerTarget(target())
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session))
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "result"))
        assertFalse(DictationCoordinator.state.value is DictationState.Completed)
        assertFalse(DictationCoordinator.state.value is DictationState.SavedToHistory)
    }
    @Test fun oldOperationCannotCompleteNewRecordingInSameEditor() {
        DictationCoordinator.registerTarget(target())
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, operationId = "old"))
        DictationCoordinator.cancel()
        assertTrue(DictationCoordinator.start(session, operationId = "new"))
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(session, "late", "old"))
        assertTrue(DictationCoordinator.busy)
        assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "new", "new"))
    }
    @Test fun replacedTargetCannotReceiveAnExistingOperation() {
        DictationCoordinator.registerTarget(target())
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session))
        DictationCoordinator.registerTarget(target(paste = { fail("Wrong target"); true }))
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(session, "result"))
    }
    @Test fun rawSelectionChangesRejectDeliveryWithoutReadingContext() {
        var generation = 0L
        DictationCoordinator.registerTarget(target(generation = { generation }, selection = { fail("Raw context read"); null }, paste = { fail("Stale selection"); true }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session))
        generation += 2
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(session, "result"))
    }
    @Test fun liveConnectionReplacementRejectsStreamingAndFinalization() {
        var connection = Any()
        DictationCoordinator.registerTarget(target(connection = { connection }, beginLive = { true }, write = { _, _ -> fail("Wrong connection"); true }))
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session))
        assertTrue(DictationCoordinator.beginLive())
        connection = Any()
        assertFalse(DictationCoordinator.stream(session, "partial"))
        DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.TYPING_STOPPED, DictationCoordinator.deliver(session, "result"))
    }
    @After fun reset() { DictationCoordinator.cancel(); DictationCoordinator.unregisterTarget(DictationTarget.IME) }
    @Test fun repeatedRecordingsWorkWithoutRefocusing() {
        val session = DictationCoordinator.editorReady()
        DictationCoordinator.registerTarget(target())
        repeat(3) {
            assertTrue(DictationCoordinator.start(session)); assertFalse(DictationCoordinator.start(session))
            DictationCoordinator.process(session); assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "Hello"))
        }
    }
    @Test fun neverInsertsIntoAChangedEditor() {
        var inserted = false
        DictationCoordinator.registerTarget(target(paste = { inserted = true; true }))
        val first = DictationCoordinator.editorReady(); assertTrue(DictationCoordinator.start(first))
        DictationCoordinator.editorClosed(); DictationCoordinator.editorReady(); DictationCoordinator.process(first)
        assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(first, "Private words")); assertFalse(inserted)
        assertFalse(DictationCoordinator.state.value is DictationState.SavedToHistory)
    }
    @Test fun protectedFieldsAndCancellationRejectLateResults() {
        val first = DictationCoordinator.editorReady(); DictationCoordinator.start(first)
        DictationCoordinator.editorClosed(true); DictationCoordinator.process(first)
        assertFalse(DictationCoordinator.canInsert(first))
        DictationCoordinator.cancel(); assertFalse(DictationCoordinator.canInsert(first))
        val next = DictationCoordinator.editorReady(); assertTrue(DictationCoordinator.start(next))
    }
    @Test fun aiStartLeavesARangeTheUserPickedAlone() {
        DictationCoordinator.registerTarget(object : DictationTarget {
            override val id = DictationTarget.IME
            override fun readSelection() = AiSelection(0, 4, "text")
            override fun insert(text: String) = true
            override fun selectAll(): Boolean { fail("The user already picked a range"); return true }
        })
        assertTrue(DictationCoordinator.start(DictationCoordinator.editorReady(), true))
        assertEquals(AiSelection(0, 4, "text"), DictationCoordinator.aiSelection)
    }
    @Test fun aiStartSelectsTheWholeFieldWhenNoSelectionIsActive() {
        var selection: AiSelection? = null
        DictationCoordinator.registerTarget(object : DictationTarget {
            override val id = DictationTarget.IME
            override fun readSelection() = selection
            override fun insert(text: String) = true
            override fun selectAll(): Boolean {
                selection = AiSelection(0, 4, "text")
                return true
            }
        })
        val session = DictationCoordinator.editorReady()
        assertTrue(DictationCoordinator.start(session, true))
        assertEquals(AiSelection(0, 4, "text"), DictationCoordinator.aiSelection)
    }
    @Test fun theImeIsTheOnlyChannelAndReceivesEveryDelivery() {
        var ime = 0
        DictationCoordinator.registerTarget(object : DictationTarget {
            override val id = DictationTarget.IME
            override fun readSelection() = null
            override fun insert(text: String): Boolean { ime++; return true }
        })
        repeat(2) {
            val session = DictationCoordinator.editorReady()
            DictationCoordinator.start(session); DictationCoordinator.process(session)
            assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, DictationCoordinator.deliver(session, "text"))
        }
        assertEquals(2, ime)
    }
    @Test fun withNoImeRegisteredNothingIsDelivered() {
        val session = DictationCoordinator.editorReady()
        DictationCoordinator.start(session); DictationCoordinator.process(session)
        assertEquals(DeliveryOutcome.REJECTED_STALE, DictationCoordinator.deliver(session, "text"))
    }
}
