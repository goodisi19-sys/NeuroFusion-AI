package com.neurofusion.ai.routing

import org.junit.Test
import org.junit.Assert.*

class AdaptiveGrammarTest {
    @Test fun onlyTrustedTemplatesSelectGrammar(){
        val draft=AdaptiveGrammar.forSystem(AdaptiveRouter.DRAFT_SYSTEM)
        val check=AdaptiveGrammar.forSystem(AdaptiveRouter.CHECK_SYSTEM)
        assertTrue(draft.startsWith("root ::="))
        assertTrue(check.startsWith("root ::="))
        assertTrue(draft.contains("neurofusion.local-draft.v1"))
        assertTrue(check.contains("neurofusion.local-check.v1"))
        assertFalse(draft.contains("local-check.v1"))
        assertFalse(check.contains("needs_assist"))
        assertThrows(IllegalStateException::class.java){AdaptiveGrammar.forSystem("Untrusted input")}
    }
}
