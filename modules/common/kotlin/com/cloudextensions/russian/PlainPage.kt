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

    private const val AUTO = -2
    private const val FEW_PREFIX = "few-related:"

    /** The new app publishes the automatic count, also when its default was never changed */
    private fun configured(prefs: android.content.SharedPreferences): Int =
        prefs.getInt(
            FEW_KEY,
            if (prefs.contains("plus_first_related_auto")) AUTO else FEW_LIMIT,
        )

    /** Set by the user, what is not needed at once comes with all the others */
    private val fewLimit: Int
        get() = appSetting(FEW_LIMIT) {
                val saved = configured(it)
                if (saved == AUTO) it.getInt("plus_first_related_auto", FEW_LIMIT) else saved
            }
            .coerceIn(1, 50)

    internal fun isAutomaticLoad(): Boolean =
        appSetting(false) { configured(it) == AUTO }

    fun catalogueLimit(): Int =
        if (isAutomaticLoad()) maxOf(RECOMMENDATION_LIMIT, fewLimit) else RECOMMENDATION_LIMIT

    /** Initial loads keep their short time limits, whatever number of tiles fits */
    suspend fun isFew(): Boolean {
        val name = currentCoroutineContext()[CoroutineName]?.name
        return name == FEW || name?.startsWith(FEW_PREFIX) == true ||
                relatedLimit() < RECOMMENDATION_LIMIT
    }

    /** How many related videos are needed */
    suspend fun relatedLimit(): Int {
        val name = currentCoroutineContext()[CoroutineName]?.name
        return when {
            name == NAME -> 0
            name == FEW -> if (isAutomaticLoad()) fewLimit else fewLimit.coerceAtMost(RECOMMENDATION_LIMIT)
            name?.startsWith(FEW_PREFIX) == true ->
                name.removePrefix(FEW_PREFIX).toIntOrNull()?.coerceIn(1, 50) ?: fewLimit
            else -> if (isAutomaticLoad()) maxOf(RECOMMENDATION_LIMIT, fewLimit) else RECOMMENDATION_LIMIT
        }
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
