package ai.saarthi.net

/**
 * Single source of truth for the resolved Saarthi backend URL across Flutter and Android native.
 * Flutter resolves the healthy host via /v1/health/live and pushes it here via MethodChannel.
 */
object BackendConfig {
    @Volatile
    var baseUrl: String? = null
        private set

    fun set(url: String?) {
        val clean = url?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            baseUrl = clean
        }
    }

    fun clear() {
        baseUrl = null
    }

    fun deriveWsUrl(
        baseUrl: String,
        sessionId: String,
        resume: Boolean = false,
        lastAckSeq: Int = 0,
    ): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        val wsBase = when {
            trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
            trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
            trimmed.startsWith("wss://") || trimmed.startsWith("ws://") -> trimmed
            else -> "ws://$trimmed"
        }
        return "$wsBase/v1/sessions/$sessionId/stream?resume=$resume&last_ack_seq=$lastAckSeq"
    }
}
