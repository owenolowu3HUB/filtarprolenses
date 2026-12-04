package com.flatcam.app

/**
 * Names for the numbers the camera uses for its movie "File Format" (0xD241) and "Record Setting" (0xD242).
 *
 * Sony's USB table gives numbers, not names. [sure] is false where a name has not been matched against any
 * camera report; the app marks those so they can be checked with a short test clip. Numbers that are not listed
 * are shown as plain option numbers. Only values the camera itself offers are ever sent.
 */
object SonyMovieCodes {
    const val FILE_FORMAT = 0xD241
    const val RECORD_SETTING = 0xD242
    const val LIVE_VIEW_QUALITY = 0xD26A

    class Name(val text: String, val sure: Boolean) {
        val shown get() = if (sure) text else "$text  (unconfirmed)"
    }

    private val formats = mapOf(
        8L to Name("XAVC S 4K (3840×2160)", false),
        9L to Name("XAVC S HD (1920×1080)", false),
        3L to Name("AVCHD (1920×1080)", false),
    )

    // The HD numbers match the lists that two Sony bodies report against the order of Sony's HD menu.
    private val records = mapOf(
        1L to Name("HD 60p 50M", true), 24L to Name("HD 60p 25M", true),
        2L to Name("HD 30p 50M", true), 26L to Name("HD 30p 16M", true),
        3L to Name("HD 24p 50M", true),
        28L to Name("HD 120p 100M", true), 30L to Name("HD 120p 60M", true),
        4L to Name("HD 50p 50M", true), 25L to Name("HD 50p 25M", true),
        5L to Name("HD 25p 50M", true), 27L to Name("HD 25p 16M", true),
        29L to Name("HD 100p 100M", false), 31L to Name("HD 100p 60M", false),
        32L to Name("4K 30p 100M", false), 33L to Name("4K 25p 100M", false), 34L to Name("4K 24p 100M", false),
        35L to Name("4K 30p 60M", false), 36L to Name("4K 25p 60M", false), 37L to Name("4K 24p 60M", false),
    )

    fun name(code: Int, value: Long): String = when (code) {
        FILE_FORMAT -> formats[value]?.shown
        RECORD_SETTING -> records[value]?.shown
        else -> null
    } ?: "Camera option $value"

    /** One line per camera property, for sending back when something is not offered or is named wrongly. */
    fun reportLine(code: Int, type: Int, writable: Boolean, enabled: Boolean, current: Any?, choices: List<Any?>): String =
        "0x%04X type=%d %s%s current=%s choices=%s".format(
            code, type, if (writable) "rw" else "ro", if (enabled) "" else " disabled", current, choices.take(64))
}
