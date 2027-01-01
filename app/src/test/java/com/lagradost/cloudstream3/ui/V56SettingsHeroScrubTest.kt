package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.ui.player.UnifiedScrubEngine
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V56SettingsHeroScrubTest {
    private fun source(path: String): String =
        listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }.readText()

    @Test
    fun settingsAlwaysGetsAFreshComposeViewBoundToItsOwnViewLifecycle() {
        val base = source("java/com/lagradost/cloudstream3/utils/BaseComposeFragment.kt")
        val settings = source("java/com/lagradost/cloudstream3/ui/settings/SettingsFragment2.kt")
        val kept = source("java/com/lagradost/cloudstream3/ui/KeptPages.kt")
        // No retained ComposeView, no custom lifecycle owner replacing the fragment view lifecycle
        assertFalse(base.contains("retainedTabView"))
        assertFalse(base.contains("PageLifecycle"))
        assertFalse(base.contains("setViewTreeLifecycleOwner"))
        assertFalse(base.contains("DisposeOnLifecycleDestroyed"))
        assertFalse(settings.contains("keepsView"))
        assertFalse(kept.contains("addDropCallback"))
        // Every onCreateView builds a new ComposeView (DisposeOnViewTreeLifecycleDestroyed inside)
        assertTrue(base.contains("): View = createComposeView(inflater, container, savedInstanceState)"))
        val compose = listOf(
            File("../shared/src/androidMain/kotlin/com/lagradost/cloudstream4/compose/ComposeFragment.kt"),
            File("shared/src/androidMain/kotlin/com/lagradost/cloudstream4/compose/ComposeFragment.kt"),
        ).first { it.exists() }.readText()
        assertTrue(compose.contains("ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed"))
    }

    @Test
    fun heroKeepsThePreviousPictureAndNeverShowsPlainBlack() {
        val adapter = source("java/com/lagradost/cloudstream3/ui/home/HomeScrollAdapter.kt")
        val cache = source("java/com/lagradost/cloudstream3/utils/HomeThumbCache.kt")
        assertTrue(adapter.contains("HomeThumbCache.lastHeroBitmap(previewImg.context)"))
        assertTrue(adapter.contains("?: shownHero"))
        assertTrue(adapter.contains("?: lastHero"))
        assertTrue(adapter.contains("ColorDrawable(HERO_PLACEHOLDER_COLOR)"))
        assertTrue(adapter.contains("keepDrawable?.let { placeholder(it) }"))
        assertTrue(cache.contains("fun lastHeroBitmap(context: Context): Bitmap?"))
        assertTrue(cache.contains("if (isHero) rememberLastHero(app, scaled)"))
        // The stable copy is not a .jpg, so the URL manifest pruning never deletes it
        assertTrue(cache.contains("\"last_hero.img\""))
    }

    @Test
    fun dragReleaseDoesNotSeekAgainWhenThePreviewAlreadyReachedTheFinger() {
        val duration = 9_000_000L
        val finger = 4_200_000L
        // Buffering the preview frame that is already near the finger
        assertFalse(
            UnifiedScrubEngine.needsDragReleaseSeek(
                previewIssued = true, previewRendered = false,
                currentPositionMs = finger - 800L, fingerPositionMs = finger,
                playerReady = false, durationMs = duration,
            )
        )
        // Preview rendered and ready
        assertFalse(
            UnifiedScrubEngine.needsDragReleaseSeek(
                previewIssued = true, previewRendered = true,
                currentPositionMs = finger, fingerPositionMs = finger,
                playerReady = true, durationMs = duration,
            )
        )
        // The last preview never reached the finger: the release seek is still needed
        assertTrue(
            UnifiedScrubEngine.needsDragReleaseSeek(
                previewIssued = true, previewRendered = false,
                currentPositionMs = 5_000L, fingerPositionMs = finger,
                playerReady = false, durationMs = duration,
            )
        )
        // No preview at all and the player is still far from the finger
        assertTrue(
            UnifiedScrubEngine.needsDragReleaseSeek(
                previewIssued = false, previewRendered = false,
                currentPositionMs = 5_000L, fingerPositionMs = finger,
                playerReady = true, durationMs = duration,
            )
        )
    }
}
