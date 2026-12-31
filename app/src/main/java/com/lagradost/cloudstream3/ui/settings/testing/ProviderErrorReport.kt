package com.lagradost.cloudstream3.ui.settings.testing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.TestingUtils.Problem
import com.lagradost.cloudstream3.utils.TestingUtils.TestResultProvider
import com.lagradost.cloudstream4.state.LogItem
import com.lagradost.cloudstream4.state.LogLevel

internal object ProviderErrorReport {
    data class Failure(
        val name: String,
        val language: String = "",
        val result: TestResultProvider,
        val log: List<LogItem> = emptyList(),
    )

    private fun clean(text: String): String = text.trim()
        .lineSequence()
        .filterNot { it.trimStart().startsWith("at ") || it.isBlank() }
        .take(6)
        .joinToString("\n")
        .take(900)

    fun format(failures: List<Failure>): String = buildString {
        append("Provider test errors (" + failures.size + ")")
        for (failure in failures.sortedBy { siteTitle(it.name).lowercase() }) {
            val result = failure.result
            val title = siteTitle(failure.name)
            append("\n\n").append(title)
            if (title != failure.name) append(" [").append(failure.name).append("]")
            if (failure.language.isNotBlank()) append(" (").append(failure.language).append(")")
            val stage = when (result.problem) {
                Problem.HOME -> "Home / Shorts feed"
                Problem.SEARCH -> "Search"
                Problem.PAGE -> "Video page"
                Problem.VIDEO -> "Video playback"
                Problem.TIMEOUT -> "Timeout"
                Problem.CLOSED -> "App closed during test"
                null -> "Unknown error"
            }
            append(" — ").append(stage)
            val details = LinkedHashSet<String>()
            var error = result.exception
            var depth = 0
            while (error != null && depth++ < 4) {
                val message = error.message?.let(::clean).orEmpty()
                details += if (message.isNotEmpty()) error.javaClass.simpleName + ": " + message
                else error.javaClass.simpleName
                error = error.cause
            }
            val relevant = failure.log.filter {
                it.level == LogLevel.Fatal || it.level == LogLevel.Error || it.level == LogLevel.Warning
            }.ifEmpty { failure.log.takeLast(3) }
            for (item in relevant.takeLast(6)) {
                val message = clean(item.message)
                if (message.isNotEmpty() && details.none { it.contains(message) })
                    details += item.tag + ": " + message
            }
            for (detail in details) append("\n  ").append(detail.replace("\n", "\n  "))
        }
    }

    fun copy(context: Context, failures: List<Failure>) {
        if (failures.isEmpty()) {
            Toast.makeText(context, "No errors to copy", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Provider test errors", format(failures)))
            val count = failures.size
            Toast.makeText(
                context,
                "Copied " + count + if (count == 1) " error" else " errors",
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Could not copy errors", Toast.LENGTH_SHORT).show()
        }
    }
}
