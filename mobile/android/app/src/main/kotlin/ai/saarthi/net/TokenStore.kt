package ai.saarthi.net

/**
 * TokenStore — in-memory Wispr token cache with 80% lifetime auto-refresh,
 * plus optional persistence adapter for deviceJwt.
 *
 * Rules (from 02-voice-pipeline-wispr-flow.md):
 * - Refresh at 80% of token lifetime
 * - Immediate refresh on 401 from Wispr
 * - One transparent retry after refresh
 * - Wispr token is memory-only — never persisted to disk
 */
class TokenStore(
    private val jwtPersistence: JwtPersistence? = null,
) {
    interface JwtPersistence {
        fun load(): String?
        fun save(jwt: String)
        fun clear()
    }

    private var token: String? = null
    private var issuedAtMs: Long = 0L
    private var expiresAtMs: Long = 0L
    private var cachedDeviceJwt: String? = jwtPersistence?.load()

    fun hasValidToken(nowMs: Long = System.currentTimeMillis()): Boolean {
        return token != null && nowMs < expiresAtMs && !needsRefresh(nowMs)
    }

    /** Returns true when >= 80% of the token's lifetime has elapsed (or token is missing/expired). */
    fun needsRefresh(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (token == null || expiresAtMs <= issuedAtMs) return true
        if (nowMs >= expiresAtMs) return true
        val totalLifetime = expiresAtMs - issuedAtMs
        val elapsed = (nowMs - issuedAtMs).coerceAtLeast(0L)
        return elapsed * 5L >= totalLifetime * 4L
    }

    fun store(
        newToken: String,
        expiresAtMs: Long,
        issuedAtMs: Long = System.currentTimeMillis(),
    ) {
        this.token = newToken
        this.issuedAtMs = issuedAtMs
        this.expiresAtMs = expiresAtMs
    }

    fun getToken(): String? = token

    fun invalidate() {
        token = null
        issuedAtMs = 0L
        expiresAtMs = 0L
    }

    fun getDeviceJwt(): String? = cachedDeviceJwt ?: jwtPersistence?.load().also { cachedDeviceJwt = it }

    fun setDeviceJwt(jwt: String) {
        cachedDeviceJwt = jwt
        jwtPersistence?.save(jwt)
    }

    fun clearDeviceJwt() {
        cachedDeviceJwt = null
        jwtPersistence?.clear()
    }
}
