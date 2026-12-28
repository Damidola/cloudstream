package com.cloudextensions.russian

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking

private const val LIMIT = 999
private const val MANY_REQUESTS = 21

internal fun testPageTotals() = runBlocking {
    for (last in listOf(1, 2, 3, 5, 17, 100, 401, 998, LIMIT)) {
        val requests = AtomicInteger()
        val totals =
            PageTotals(null, 24, LIMIT) { _, page ->
                requests.incrementAndGet()
                page < last
            }
        val found = totals.lastPage("query")
        verify(found <= last && last - found <= last / 40, "last page $last, found $found")
        verify(requests.get() <= MANY_REQUESTS, "requests for $last pages: ${requests.get()}")
        verify(totals.of("query") == found * 24, "total of $last pages")
        val before = requests.get()
        totals.of("Query")
        verify(requests.get() == before, "a total is only counted once")
    }
    val broken = PageTotals(null, 24, LIMIT) { _, _ -> throw IOException() }
    verify(broken.of("query") == null, "no total without an answer")
    verify(
        ReliableProvider(FixtureProvider()).videoLength("https://example.org/watch/unknown") == null,
        "unknown length",
    )
    Metadata.rememberDuration("https://example.org/watch/length-1", "57:08")
    verify(
        ReliableProvider(FixtureProvider()).videoLength("https://example.org/watch/length-1") ==
            57 * 60 + 8,
        "listed length",
    )
}
