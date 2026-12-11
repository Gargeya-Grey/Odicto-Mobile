package app.odicto.mobile.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HinglishTransliteratorTest {
    private fun h(text: String) = HinglishTransliterator.toHinglish(text)

    @Test fun textWithoutDevanagariIsReturnedAsTheSameInstance() {
        for (text in listOf("", "plain english", "Hello, world! 123 https://odicto.app/x?y=1 😀\n", "naïve café — ok")) {
            assertSame(text, h(text))
            assertFalse(HinglishTransliterator.containsDevanagari(text))
        }
    }

    @Test fun pureHindiSentencesReadAsTextingHinglish() {
        assertEquals("Main theek hoon.", h("मैं ठीक हूँ।"))
        assertEquals("Kya tum kal aaoge?", h("क्या तुम कल आओगे?"))
        assertEquals("Mujhe nahi pata, yaar.", h("मुझे नहीं पता, यार।"))
        assertEquals("Chalo phir kal milte hain.", h("चलो फिर कल मिलते हैं।"))
        assertEquals("Haan, bilkul zaroor.", h("हाँ, बिल्कुल ज़रूर।"))
    }

    @Test fun englishInsideHindiStaysExactlyAsSpoken() {
        assertEquals("Mujhe yeh meeting kal 5 baje chahiye.", h("मुझे यह meeting कल 5 बजे चाहिए।"))
        assertEquals("Hello. Main yahan hoon! Aur tum?", h("Hello. मैं यहाँ हूँ! और तुम?"))
        assertEquals("send the PDF aur call karo", h("send the PDF और call करो"))
    }

    @Test fun dandaAndDigitsBecomeLatinPunctuationAndNumbers() {
        assertEquals("2026 mein.", h("२०२६ में ।"))
        assertEquals("Ek. Do.", h("एक। दो॥"))
        assertEquals("0123456789", h("०१२३४५६७८९"))
    }

    @Test fun nuktaFormsConjunctsAndAnusvaraFollowHindiSounds() {
        assertEquals("Qila zindagi film khush", h("क़िला ज़िंदगी फ़िल्म ख़ुश"))
        // Precomposed nukta letters read the same as base letter plus nukta.
        assertEquals(h("क़िला"), h("क़िला"))
        assertEquals("Mitra dharm gyaan yagya", h("मित्र धर्म ज्ञान यज्ञ"))
        assertEquals("Kshama trishool shraddha", h("क्षमा त्रिशूल श्रद्धा"))
        assertEquals("Kambal sambandh andar", h("कंबल संबंध अंदर"))
        assertEquals("Chaand", h("चाँद"))
    }

    @Test fun englishWordsSpokenInsideHindiComeBackInEnglishSpelling() {
        assertEquals(
            "Mujhe kal ki meeting ka schedule confirm karna hai. Please calendar check kar lo aur client ko email bhej do.",
            h("मुझे कल की मीटिंग का स्केड्यूल कन्फर्म करना है। प्लीज कैलेंडर चेक कर लो और क्लाइंट को ईमेल भेज दो।"),
        )
        assertEquals("Aaj office mein bahut traffic tha isliye presentation late start hua.", h("आज ऑफिस में बहुत ट्रैफिक था इसलिए प्रेजेंटेशन लेट स्टार्ट हुआ।"))
        assertEquals(
            "Actually weekend par movie dekhne ka plan hai. Tickets online book kar lena aur restaurant mein table bhi reserve kar dena.",
            h("एक्चुअली वीकेंड पर मूवी देखने का प्लान है। टिकट्स ऑनलाइन बुक कर लेना और रेस्टोरेंट में टेबल भी रिज़र्व कर देना।"),
        )
        // "डिप्लॉयमेंट" is in no list: the sound check finds it.
        assertEquals(
            "Deployment ke baad dashboard par authentication ka error aa raha hai, repository mein subscription wala code check karo.",
            h("डिप्लॉयमेंट के बाद डैशबोर्ड पर ऑथेंटिकेशन का एरर आ रहा है, रिपॉजिटरी में सब्सक्रिप्शन वाला कोड चेक करो।"),
        )
        assertEquals(
            "Infrastructure, microservices, Kubernetes, performance, optimization, notification, verification, implementation, documentation, integration",
            h("इंफ्रास्ट्रक्चर, माइक्रोसर्विसेज, कुबेरनेटिस, परफॉर्मेंस, ऑप्टिमाइजेशन, नोटिफिकेशन, वेरिफिकेशन, इम्प्लीमेंटेशन, डॉक्यूमेंटेशन, इंटीग्रेशन"),
        )
    }

    @Test fun twoWordExpressionsAcronymsAndHindiLookalikesAreToldApart() {
        assertEquals(
            "Wi-Fi ka password OTP se reset hoga. Badi cheez ka arth yahi hai. I am sorry, weight loss ke liye gym jana hai.",
            h("वाई-फाई का पासवर्ड ओटीपी से रीसेट होगा। बड़ी चीज़ का अर्थ यही है। आई एम सॉरी, वेट लॉस के लिए जिम जाना है।"),
        )
        // Hindi words that sound like English words ("सरकार", "समाचार", "संसार") stay Hindi.
        assertEquals(
            "Sarkaar ne bilkul sahi kaha, mushkil samay mein parivaar aur samaachaar donon jaroori hain. Namaskaar, kalaakaar ka sansaar alag hai.",
            h("सरकार ने बिल्कुल सही कहा, मुश्किल समय में परिवार और समाचार दोनों जरूरी हैं। नमस्कार, कलाकार का संसार अलग है।"),
        )
        assertEquals("Rang laakar bankar", h("रंग लाकर बनकर"))
        // "पे" is also the Hindi word for "on": a name of a payment app must not replace it.
        assertEquals("Main phone pe baat kar raha hoon. Google pe search karo.", h("मैं फोन पे बात कर रहा हूँ। गूगल पे सर्च करो।"))
    }

    @Test fun schwaDeletionDropsTheSilentA() {
        assertEquals("Karna samajhna ladka matlab bahut", h("करना समझना लड़का मतलब बहुत"))
        assertEquals("Badalna nikalna sunkar kamra", h("बदलना निकलना सुनकर कमरा"))
        assertEquals("Aadmi jaankaari patthar", h("आदमी जानकारी पत्थर"))
        assertEquals("Satya priya", h("सत्य प्रिय"))
        assertEquals("single-syllable words keep their vowel", "Na", h("न"))
    }

    @Test fun glidesAndFinalNasalsAreWrittenTheWayPeopleType() {
        assertEquals("Liye gaye nayi karein baatein", h("लिए गए नई करें बातें"))
        assertEquals("Logon", h("लोगों"))
    }

    @Test fun emojisUrlsPunctuationAndLineBreaksArePreserved() {
        assertEquals("check https://x.com/a?b=1 😀 theek hai", h("check https://x.com/a?b=1 😀 ठीक है"))
        assertEquals("Kya?\nHaan!\n\n\"Theek\" (hai)", h("क्या?\nहाँ!\n\n\"ठीक\" (है)"))
        assertEquals("a\tb ", h("a\tb ").let { it }) // no Devanagari: identity
        assertEquals("Om", h("ॐ"))
    }

    @Test fun onlySentenceStartsAreCapitalized() {
        assertEquals("Main aaya. Aur phir gaya", h("मैं आया। और फिर गया"))
        assertEquals("okay main aaya", h("okay मैं आया"))
        assertEquals("a segment that continues a sentence stays lowercase", "aur phir", HinglishTransliterator.toHinglish("और फिर", capitalizeStart = false))
        assertEquals("Theek", HinglishTransliterator.toHinglish("ठीक", capitalizeStart = true))
    }

    @Test fun neverLeavesDevanagariBehindAndStaysFast() {
        val samples = listOf("ऋषि ऐनक औरत ऊँट ईख इमली उल्लू एड़ी ओखली", "दुःख कृपया ॐ", "ऑफ़िस ऍप ॲ", "क्‍ष", "ि", "ँ")
        for (text in samples) assertFalse(text, HinglishTransliterator.containsDevanagari(h(text)))
        val sentence = "मुझे यह meeting कल 5 बजे चाहिए, ठीक है? चलो फिर मिलते हैं।"
        repeat(2_000) { h(sentence) }
        val start = System.nanoTime()
        repeat(2_000) { h(sentence) }
        val micros = (System.nanoTime() - start) / 2_000 / 1_000
        assertTrue("about ${micros}µs per sentence", micros < 1_000)
    }

    @Test fun isSafeAcrossThreads() {
        val expected = h("मैं ठीक हूँ, और तुम?")
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val threads = (1..8).map { Thread { repeat(500) { if (h("मैं ठीक हूँ, और तुम?") != expected) failures.incrementAndGet() } } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(0, failures.get())
    }
}
