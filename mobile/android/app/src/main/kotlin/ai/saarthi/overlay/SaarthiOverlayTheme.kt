package ai.saarthi.overlay

/**
 * Unified Android overlay palette matching Flutter's SaarthiColors (app_theme.dart).
 * Defined as compile-time ARGB ints for zero-allocation Canvas drawing and unit-test parity.
 */
object SaarthiOverlayTheme {
    // Core Flutter SaarthiColors equivalents
    const val CREAM_BG: Int = 0xFFFBF6F0.toInt()
    const val CARD_WARM: Int = 0xFFFDF7F0.toInt()
    const val CARD_WARM_SURFACE: Int = 0xFAFDF7F0.toInt()
    const val PEACH_SOFT: Int = 0xFFF5E2D0.toInt()
    const val PEACH_BORDER: Int = 0xFFEBD2BC.toInt()
    const val TERRACOTTA: Int = 0xFF8C4A1A.toInt()
    const val AMBER_GLOW: Int = 0xFFD97736.toInt()
    const val HIGHLIGHT_GOLD: Int = 0xFFFFB300.toInt()
    const val INK_DARK: Int = 0xFF2B1B10.toInt()
    const val INK_MUTED: Int = 0xFF705847.toInt()

    // Highlight / Glow / Cursor derived tokens (dual-contrast over light & dark apps)
    const val HIGHLIGHT_FILL: Int = 0x1EFFB300
    const val HIGHLIGHT_CONTRAST_OUTLINE: Int = 0xCC2B1B10.toInt()
    const val GLOW_AMBER_OUTER: Int = 0x44D97736
    const val GLOW_AMBER_MID: Int = 0x88D97736.toInt()
    const val CURSOR_CORE: Int = 0xFFFFFFFF.toInt()
    const val CURSOR_HALO: Int = 0xCCFFB300.toInt()
    const val CURSOR_TRAIL: Int = 0x88D97736.toInt()
    const val TETHER_LINE: Int = 0x66D97736

    // Action / Status semantic tokens
    const val WHITE: Int = 0xFFFFFFFF.toInt()
    const val STATUS_SUCCESS: Int = 0xFF2E7D32.toInt()
    const val STATUS_SPEAKING: Int = 0xFFD97736.toInt()
    const val STATUS_HOLD: Int = 0xFF8C4A1A.toInt()
    const val NOTICE_BG: Int = 0xFFF5E2D0.toInt()
    const val NOTICE_INK: Int = 0xFF6B3813.toInt()
    const val STOP_SURFACE: Int = 0xFFFBE6E2.toInt()
    const val STOP_INK: Int = 0xFF8C261A.toInt()

    // MicBubble / Waveform / Circle-to-Ask accent tokens
    const val BUBBLE_LISTENING: Int = 0xFFD97736.toInt()
    const val BUBBLE_THINKING: Int = 0xFF6B3813.toInt()
    const val WAVEFORM_CORE: Int = 0xFFFFB300.toInt()
    const val WAVEFORM_EDGE: Int = 0x66D97736
    const val CIRCLE_SCRIM: Int = 0xB31A110B.toInt()
    const val CIRCLE_HINT_INK: Int = 0xF0FFFBF5.toInt()
}
