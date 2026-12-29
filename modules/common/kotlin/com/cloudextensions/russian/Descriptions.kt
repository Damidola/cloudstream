package com.cloudextensions.russian

import android.content.Context
import com.lagradost.cloudstream3.CloudStreamApp

private const val KEY = "plus_descriptions"

/** The text below a video is off unless it is turned on in the settings of CloudStream+, then
 * nothing has to be loaded or translated only for it. */
object Descriptions {
    val areWanted: Boolean
        get() =
            try {
                val context = CloudStreamApp.context as? Context
                context
                    ?.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)
                    ?.getBoolean(KEY, false) ?: true
            } catch (_: Exception) {
                true
            } catch (_: LinkageError) {
                true
            } catch (_: NotImplementedError) {
                true
            }
}
