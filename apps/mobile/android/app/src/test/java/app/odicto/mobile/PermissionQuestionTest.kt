package app.odicto.mobile

import app.odicto.mobile.plugins.PermissionQuestion.wasNeverShown
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android stops asking after two refusals. Then "Allow" has to lead somewhere else, and only then. */
class PermissionQuestionTest {
    @Test fun afterTwoRefusalsAndroidAnswersAtOnceAndShowsNothing() {
        assertTrue(wasNeverShown(granted = false, explainBefore = false, explainAfter = false, tookMs = 120))
        assertTrue(wasNeverShown(granted = false, explainBefore = false, explainAfter = false, tookMs = 700))
    }

    @Test fun aPersonWhoAnsweredIsNotSentToTheSystemPage() {
        assertFalse("allowed", wasNeverShown(granted = true, explainBefore = false, explainAfter = false, tookMs = 120))
        assertFalse("first refusal", wasNeverShown(granted = false, explainBefore = false, explainAfter = true, tookMs = 500))
        assertFalse("second refusal, a quick thumb", wasNeverShown(granted = false, explainBefore = true, explainAfter = false, tookMs = 500))
        assertFalse("closed without an answer", wasNeverShown(granted = false, explainBefore = false, explainAfter = false, tookMs = 2_500))
    }
}
