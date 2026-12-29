package com.cloudextensions.russian

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.currentCoroutineContext

/** The feed of the app only wants to play a video, so it asks for the page under this name and the
 * slow search for related videos is left out. */
object PlainPage {
    const val NAME = "plain-page"

    /** The page opens with the first related videos, the app asks again for all of them */
    const val FEW = "few-related"
    private const val FEW_KEY = "plus_first_related"

    /** The same as in the app, which only saves what somebody has changed */
    private const val FEW_LIMIT = 4

    /** Set by the user, what is not needed at once comes with all the others */
    private val fewLimit: Int
        get() = appSetting(FEW_LIMIT) { it.getInt(FEW_KEY, FEW_LIMIT) }
            .coerceIn(1, RECOMMENDATION_LIMIT)

    /** How many related videos are needed */
    suspend fun relatedLimit() =
        when (currentCoroutineContext()[CoroutineName]?.name) {
            NAME -> 0
            FEW -> fewLimit
            else -> RECOMMENDATION_LIMIT
        }

    /** The homepage only needs so many videos at first, the others are loaded after they are shown */
    const val FIRST = "first-cards"
    const val FIRST_CARDS = 4

    /** A search of many sites tells how many cards it has room for, like "cards-6" */
    private const val CARDS = "cards-"
    private const val MOST_CARDS = 12

    suspend fun cardLimit(): Int =
        currentCoroutineContext()[CoroutineName]
            ?.name
            ?.takeIf { it.startsWith(CARDS) }
            ?.removePrefix(CARDS)
            ?.toIntOrNull()
            ?.coerceIn(1, MOST_CARDS) ?: FIRST_CARDS

    suspend fun isFirst() = currentCoroutineContext()[CoroutineName]?.name == FIRST

    suspend fun isWanted() = currentCoroutineContext()[CoroutineName]?.name == NAME
}
