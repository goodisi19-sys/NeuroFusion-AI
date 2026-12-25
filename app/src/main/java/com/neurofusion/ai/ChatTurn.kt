package com.neurofusion.ai

/** In-memory presentation state. Transcript is not an implicit log or training store. */
internal data class ChatTurn(val prompt:String,val label:String,val answer:String="",val notes:List<String> = emptyList()) {
    // Copy only visible answer, never prompt, metadata, or local hidden draft.
    fun copyText():String=answer
}
