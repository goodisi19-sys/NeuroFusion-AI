package com.neurofusion.ai.routing

/** Trusted static output constraints for local structured calls only. No user/model text in grammar. */
internal object AdaptiveGrammar {
    private val draft = """
        root ::= "{" ws "\"schema\"" ws ":" ws "\"neurofusion.local-draft.v1\"" ws "," ws "\"answer\"" ws ":" ws string ws "," ws "\"complexity\"" ws ":" ws complexity ws "," ws "\"confidence\"" ws ":" ws confidence ws "," ws "\"needs_assist\"" ws ":" ws boolean ws "}" ws
        complexity ::= "\"SIMPLE\"" | "\"MODERATE\"" | "\"COMPLEX\""
        confidence ::= "\"HIGH\"" | "\"MEDIUM\"" | "\"LOW\""
        boolean ::= "true" | "false"
        string ::= "\"" ([^"\\\x00-\x1f] | "\\" (["\\/bfnrt] | "u" hex hex hex hex))* "\""
        hex ::= [0-9a-fA-F]
        ws ::= [ \t\n\r]*
    """.trimIndent()
    private val check = """
        root ::= "{" ws "\"schema\"" ws ":" ws "\"neurofusion.local-check.v1\"" ws "," ws "\"verdict\"" ws ":" ws verdict ws "}" ws
        verdict ::= "\"ACCEPT\"" | "\"REJECT\"" | "\"UNCERTAIN\""
        ws ::= [ \t\n\r]*
    """.trimIndent()
    fun forSystem(system:String):String = when(system){
        AdaptiveRouter.DRAFT_SYSTEM -> draft
        AdaptiveRouter.CHECK_SYSTEM -> check
        else -> error("Unrecognized local structured template")
    }
}
