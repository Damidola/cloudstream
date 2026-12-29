package com.cloudextensions.russian

import java.util.Collections

private const val KNOWN_INTROS = 400
private const val LONGEST_INTRO_MS = 15_000L

/** Some sites put their own logo before every video and tell on the page how long it is */
object Intros {
    private val known = Collections.synchronizedMap(BoundedMap<String, Long>(KNOWN_INTROS))

    fun remember(url: String, seconds: Double?) {
        val time = ((seconds ?: return) * 1000).toLong()
        if (time in 1..LONGEST_INTRO_MS) known[videoKey(url)] = time
    }

    fun of(url: String): Long = known[videoKey(url)] ?: 0
}
