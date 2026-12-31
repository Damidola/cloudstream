package com.lagradost.cloudstream3.ui.player

/**
 * Pure state machine deciding whether the regular phone player should be preserved across a
 * bottom-navigation tab switch and restored when returning to its origin tab.
 */
internal class PlayerTabPreservationState {
    var preservedOriginTabId: Int? = null
        private set

    fun onLeavePlayerToTab(originTabId: Int?, destinationTabId: Int): Boolean {
        if (originTabId == null || originTabId == destinationTabId) {
            preservedOriginTabId = null
            return false
        }
        preservedOriginTabId = originTabId
        return true
    }

    fun shouldRestoreOnTab(destinationTabId: Int): Boolean =
        preservedOriginTabId != null && preservedOriginTabId == destinationTabId

    fun onRestored() {
        preservedOriginTabId = null
    }

    fun onClosedExplicitly() {
        preservedOriginTabId = null
    }
}

/**
 * Keeps a paused regular phone player ([CS3IPlayer] + generator reference) alive across bottom
 * navigation tab switches (e.g. Home -> Player (paused) -> Settings -> Home) so returning to
 * the origin tab rebinds the exact paused frame immediately without reloading.
 */
object PlayerTabPreserver {
    data class PreservedSession(
        val originTabId: Int,
        val generatorUuid: String,
        val generatorIndex: Int,
        val player: CS3IPlayer,
        val positionMs: Long,
        val durationMs: Long,
        val selectedLink: Pair<com.lagradost.cloudstream3.utils.ExtractorLink?, ExtractorUri?>? = null,
        val links: Set<Pair<com.lagradost.cloudstream3.utils.ExtractorLink?, ExtractorUri?>> = emptySet(),
    )

    internal fun shouldSkipLoadingObserver(
        restoredFromPreserver: Boolean,
        isPlayerActive: Boolean,
    ): Boolean = restoredFromPreserver && isPlayerActive

    private val state = PlayerTabPreservationState()

    @Volatile
    private var session: PreservedSession? = null

    fun preserve(
        originTabId: Int,
        destinationTabId: Int,
        generatorUuid: String,
        generatorIndex: Int,
        player: CS3IPlayer,
        positionMs: Long,
        durationMs: Long,
        selectedLink: Pair<com.lagradost.cloudstream3.utils.ExtractorLink?, ExtractorUri?>? = null,
        links: Set<Pair<com.lagradost.cloudstream3.utils.ExtractorLink?, ExtractorUri?>> = emptySet(),
    ): Boolean {
        if (!state.onLeavePlayerToTab(originTabId, destinationTabId)) {
            clearAndRelease()
            return false
        }
        val old = session
        if (old != null && old.player !== player) {
            runCatching { old.player.release() }
        }
        session = PreservedSession(
            originTabId = originTabId,
            generatorUuid = generatorUuid,
            generatorIndex = generatorIndex,
            player = player,
            positionMs = positionMs,
            durationMs = durationMs,
            selectedLink = selectedLink,
            links = links,
        )
        return true
    }

    fun hasSessionFor(destinationTabId: Int): Boolean =
        state.shouldRestoreOnTab(destinationTabId) && session != null

    fun peekSessionFor(destinationTabId: Int): PreservedSession? =
        if (hasSessionFor(destinationTabId)) session else null

    fun consumeForUuid(uuid: String): PreservedSession? {
        val current = session ?: return null
        if (current.generatorUuid != uuid) return null
        session = null
        state.onRestored()
        return current
    }

    fun clearAndRelease() {
        state.onClosedExplicitly()
        val old = session
        session = null
        if (old != null) {
            runCatching { old.player.release() }
        }
    }
}
