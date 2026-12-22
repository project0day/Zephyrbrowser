package com.zephyr.browser

/**
 * The home screen styles. The ids are the stored [Prefs.homeVariant] values and
 * never change meaning; an unknown id falls back to [AURORA].
 */
object HomeStyle {
    const val STANDARD = 0
    const val MINIMAL = 1
    const val CLOCK = 2
    const val SITES = 3
    const val CUSTOM = 4
    const val AURORA = 5
    const val HUB = 6
    const val FOCUS = 7
    const val TILES = 8
    const val PHOTO = 9
    const val PULT = 10
    const val ZEN = 11

    /** The styles offered in Settings, in display order; the custom page is offered apart. */
    val PICKABLE = intArrayOf(PULT, ZEN, HUB, FOCUS, TILES, PHOTO, AURORA, STANDARD, MINIMAL, CLOCK, SITES)

    fun migrate(id: Int): Int = if (id in STANDARD..ZEN) id else AURORA

    /** Styles built around the greeting, «Continue», tools and the live download. */
    fun isHub(id: Int) = id == AURORA || id == HUB

    /** Styles that show a live clock. */
    fun hasClock(id: Int) = id == CLOCK || id == FOCUS || id == PHOTO || id == ZEN
}
