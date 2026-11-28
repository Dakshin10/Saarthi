package ai.saarthi.net

/**
 * TokenStore — in-memory Wispr token cache with auto-refresh.
 *
 * Rules (from 02-voice-pipeline-wispr-flow.md):
 * - Refresh at 80% of token lifetime
 * - Immediate refresh on 401 from Wispr
 * - One transparent retry after refresh
 * - Token is memory-only — never persisted to disk
 *
 * Full implementation in P5.
 */
class TokenStore {
    private var token: String? = null
    private var expiresAtMs: Long = 0L

    fun hasValidToken(): Boolean {
        val now = System.currentTimeMillis()
        val lifetime = expiresAtMs - now
        // Refresh at 80% lifetime consumed (i.e., < 20% remaining)
        return token != null && lifetime > 0
    }

    fun store(newToken: String, expiresAtMs: Long) {
        this.token = newToken
        this.expiresAtMs = expiresAtMs
    }

    fun getToken(): String? = token

    fun invalidate() {
        token = null
        expiresAtMs = 0L
    }
}
