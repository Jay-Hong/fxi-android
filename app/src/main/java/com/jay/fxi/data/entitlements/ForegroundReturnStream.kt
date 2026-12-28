package com.jay.fxi.data.entitlements

import com.jay.fxi.data.remote.TopicForegroundStream

/** Each return of the app to the foreground (D5). Registered once, on Main. */
fun interface ForegroundReturnStream {
    fun observe(onReturn: () -> Unit)
}

/**
 * Returns told from [foreground]'s changes. The process's first time in the foreground is not a return; every later one is,
 * because the stream delivers a second `true` only after a real `false`.
 */
internal class ProcessForegroundReturns(private val foreground: TopicForegroundStream) : ForegroundReturnStream {
    override fun observe(onReturn: () -> Unit) {
        var seen = false
        foreground.observe { inForeground ->
            if (inForeground) {
                if (seen) onReturn()
                seen = true
            }
        }
    }
}
