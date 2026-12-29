package com.cloudextensions.russian

import android.content.Context
import android.content.SharedPreferences
import com.lagradost.cloudstream3.CloudStreamApp

private const val KEY = "plus_descriptions"

/** The text below a video is off unless it is turned on in the settings of CloudStream+, then
 * nothing has to be loaded or translated only for it. */
object Descriptions {
    val areWanted: Boolean
        get() = appSetting(true) { it.getBoolean(KEY, false) }
}

/** @param default Without the app, or if it does not have such a setting */
internal fun <T> appSetting(default: T, read: (SharedPreferences) -> T): T =
    try {
        val context = CloudStreamApp.context as? Context
        context
            ?.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)
            ?.let(read) ?: default
    } catch (_: Exception) {
        default
    } catch (_: LinkageError) {
        default
    } catch (_: NotImplementedError) {
        default
    }
