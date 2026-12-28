package com.cloudextensions.russian

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.currentCoroutineContext

/** The feed of the app only wants to play a video, so it asks for the page under this name and the
 * slow search for related videos is left out. */
object PlainPage {
    const val NAME = "plain-page"

    /** The page opens with the first related videos, the app asks again for all of them */
    const val FEW = "few-related"
    private const val FEW_LIMIT = 2

    /** How many related videos are needed */
    suspend fun relatedLimit() =
        when (currentCoroutineContext()[CoroutineName]?.name) {
            NAME -> 0
            FEW -> FEW_LIMIT
            else -> RECOMMENDATION_LIMIT
        }

    suspend fun isWanted() = currentCoroutineContext()[CoroutineName]?.name == NAME
}
