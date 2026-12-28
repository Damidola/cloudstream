package com.cloudextensions.russian

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.currentCoroutineContext

/** The feed of the app only wants to play a video, so it asks for the page under this name and the
 * slow search for related videos is left out. */
object PlainPage {
    const val NAME = "plain-page"

    suspend fun isWanted() = currentCoroutineContext()[CoroutineName]?.name == NAME
}
