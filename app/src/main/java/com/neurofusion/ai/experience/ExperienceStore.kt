package com.neurofusion.ai.experience

import android.content.Context

/** One process-wide instance; consumers open/mutate on Dispatchers.IO. */
internal object ExperienceStore {
    private var instance:ExperienceEngine?=null
    @Synchronized fun get(context:Context):ExperienceEngine {
        return instance ?: ExperienceEngine(context.applicationContext.filesDir.toPath().resolve("experience.json"),System::currentTimeMillis)
            .also { instance=it }
    }
}
