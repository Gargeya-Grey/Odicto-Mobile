package app.odicto.mobile.ime

import app.odicto.mobile.dictation.DeliveryOutcome
import app.odicto.mobile.dictation.VoiceSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** What a dictation does to a real text field, through the keyboard service itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceInEditorTest {
    @Test fun anAiAnswerReplacesTheWholeFieldWhenNothingIsHighlighted() {
        HostedEditor("make this polite", cursor = 4).use { host ->
            host.startVoice("ai")
            assertEquals("the field shows what will be rewritten", 0 to 16, host.selection)
            assertNotEquals(DeliveryOutcome.REJECTED_STALE, host.deliver("Could you please do this?"))
            assertEquals("Could you please do this?", host.text)
        }
    }

    /** Before Android 12 the keyboard learns the range only from the field's later report. */
    @Config(sdk = [28])
    @Test fun anAiAnswerReplacesTheWholeFieldOnOlderAndroid() {
        HostedEditor("make this polite", cursor = 4).use { host ->
            host.startVoice("ai")
            assertNotEquals(DeliveryOutcome.REJECTED_STALE, host.deliver("Could you please do this?"))
            assertEquals("Could you please do this?", host.text)
        }
    }

    @Test fun cancellingAiPutsTheCursorBackWhereItWas() {
        HostedEditor("make this polite", cursor = 4).use { host ->
            host.startVoice("ai")
            VoiceSession.cancel(host.service); host.settle()
            assertEquals("a highlighted field loses everything to the next key", 4 to 4, host.selection)
            host.type("!")
            assertEquals("make! this polite", host.text)
        }
    }

    @Test fun aFailedAiRequestPutsTheCursorBackWhereItWas() {
        HostedEditor("make this polite", cursor = 4).use { host ->
            host.startVoice("ai")
            VoiceSession.fail("Gemini did not answer in time."); host.settle()
            assertEquals(4 to 4, host.selection)
        }
    }

    @Test fun aSelectionTheUserMadeIsStillThereAfterACancel() {
        HostedEditor("make this polite", cursor = 5, selectionEnd = 9).use { host ->
            host.startVoice("ai")
            VoiceSession.cancel(host.service); host.settle()
            assertEquals(5 to 9, host.selection)
        }
    }

    @Test fun aCursorTheUserMovedMeanwhileStaysThere() {
        HostedEditor("make this polite", cursor = 4).use { host ->
            host.startVoice("ai")
            host.touch(10)
            VoiceSession.cancel(host.service); host.settle()
            assertEquals(10 to 10, host.selection)
        }
    }

    @Test fun aLateReportOfTheLastTypedLetterDoesNotDiscardTheAnswer() {
        HostedEditor("make this polit").use { host ->
            host.connection.commitText("e", 1)
            host.startVoice("ai")
            assertNotEquals(DeliveryOutcome.REJECTED_STALE, host.deliver("Could you please do this?"))
            assertEquals("Could you please do this?", host.text)
        }
    }

    @Test fun wordsThatArriveAreConfirmed() {
        HostedEditor("Hello ").use { host ->
            host.startVoice("raw")
            assertEquals(DeliveryOutcome.CONFIRMED, host.deliver("world."))
            assertEquals("Hello world.", host.text)
            assertEquals("Text inserted", VoiceSession.state.value.message)
        }
    }

    @Config(sdk = [28])
    @Test fun wordsThatArriveAreConfirmedOnOlderAndroid() {
        HostedEditor("Hello ").use { host ->
            host.startVoice("raw")
            assertEquals(DeliveryOutcome.CONFIRMED, host.deliver("world."))
        }
    }

    @Test fun anAiAnswerThatArrivesIsConfirmed() {
        HostedEditor("make this polite", cursor = 4).use { host ->
            host.startVoice("ai")
            assertEquals(DeliveryOutcome.CONFIRMED, host.deliver("Could you please do this?"))
        }
    }

    @Test fun aLiveDictationThatArrivesIsConfirmed() {
        HostedEditor("Hello ").use { host ->
            host.startVoice("live")
            assertEquals(DeliveryOutcome.CONFIRMED, host.deliver("world."))
            assertEquals("Hello world.", host.text)
        }
    }

    @Test fun anAppThatShowsTheWordsAMomentLaterIsConfirmed() {
        HostedEditor("Hello ").use { host ->
            host.startVoice("raw")
            host.connection.appliesAfterMs = 60
            assertEquals(DeliveryOutcome.CONFIRMED, host.deliver("world."))
        }
    }

    /** Its answer is not a proof either way. What stands in the field is. */
    @Test fun wordsThatArriveAreConfirmedEvenWhenTheAppSaysNo() {
        for (mode in listOf("raw", "live")) HostedEditor("Hello ").use { host ->
            host.startVoice(mode)
            host.connection.saysNo = true
            assertEquals(mode, DeliveryOutcome.CONFIRMED, host.deliver("world."))
            assertEquals("Hello world.", host.text)
        }
    }

    @Test fun anAppThatSaysNoAndCannotBeReadIsNeverCalledUnchanged() {
        HostedEditor("Hello ").use { host ->
            host.startVoice("raw")
            host.connection.saysNo = true; host.connection.readable = false
            assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, host.deliver("world."))
            assertEquals("Check the field · Tap Copy if the text is missing", VoiceSession.state.value.message)
        }
    }

    @Test fun anAppThatCannotBeReadIsNotConfirmed() {
        HostedEditor("Hello ").use { host ->
            host.startVoice("raw")
            host.connection.readable = false
            assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, host.deliver("world."))
        }
    }

    /** The same words already stand before the cursor, so looking at the text alone would be fooled. */
    @Test fun wordsThatTheAppDroppedAreNeverConfirmed() {
        HostedEditor("yes").use { host ->
            host.startVoice("raw")
            host.connection.drops = true
            assertEquals(DeliveryOutcome.ACCEPTED_UNVERIFIED, host.deliver("yes"))
        }
    }

    @Test fun choosingAiLeavesTheTextAlone() {
        HostedEditor("make this polite", cursor = 4).use { host ->
            VoiceSession.mode(host.service, "ai"); host.settle()
            assertEquals("a highlighted field loses everything to the next key", 4 to 4, host.selection)
        }
    }
}
