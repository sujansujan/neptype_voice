package com.neptype.voice.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DictionaryRepositoryTest {

    @Test
    fun replacesLatinWordsCaseInsensitivelyOnWordBoundaries() {
        val rules = listOf(
            DictionaryRule("nep type", "NepType"),
            DictionaryRule("api", "API")
        )
        assertEquals(
            "Use NepType for API rapid testing",
            DictionaryRepository.applyRules("Use nep type for api rapid testing", rules)
        )
    }

    @Test
    fun replacesDevanagariTermsCleanly() {
        val rules = listOf(
            DictionaryRule("कोटेसन", "quotation"),
            DictionaryRule("नेप टाइप", "NepType")
        )
        assertEquals(
            "NepType मा quotation छ",
            DictionaryRepository.applyRules("नेप टाइप मा कोटेसन छ", rules)
        )
    }
}
