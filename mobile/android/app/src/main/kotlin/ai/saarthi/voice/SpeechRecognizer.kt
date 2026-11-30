package ai.saarthi.voice

/**
 * Swappable speech-to-text interface (Wispr Flow cloud today, on-device later).
 */
interface SpeechRecognizer {
    interface Listener {
        fun onFinalTranscript(text: String, detectedLanguage: String?)
        fun onError(code: String)
        fun onAutoCommit(totalPackets: Int) {}
    }

    fun open(
        wsUrl: String,
        languages: List<String>,
        listener: Listener,
        appName: String? = null,
        dictionaryContext: List<String> = emptyList(),
    )

    fun sendPacket(packet: Packetizer.Packet)

    fun commit(totalPackets: Int)

    fun commitNow()

    fun close()
}
