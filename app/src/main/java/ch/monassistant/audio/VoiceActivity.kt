package ch.monassistant.audio

/**
 * Distingue sa voix du bruit autour (voiture, chantier, radio). Le bruit de fond est le niveau le plus
 * bas des dernières secondes : une voix a toujours de petits silences, un moteur n'en a pas.
 */
internal class VoiceActivity {

    private val lowestPerSlot = ArrayDeque<Float>()
    private var framesInSlot = 0

    fun isVoice(level: Float): Boolean {
        if (lowestPerSlot.isEmpty() || framesInSlot >= FRAMES_PER_SLOT) {
            lowestPerSlot.addLast(level)
            if (lowestPerSlot.size > SLOTS) lowestPerSlot.removeFirst()
            framesInSlot = 0
        } else if (level < lowestPerSlot.last()) {
            lowestPerSlot[lowestPerSlot.lastIndex] = level
        }
        framesInSlot++
        val background = lowestPerSlot.min().coerceAtMost(LOUDEST_BACKGROUND)
        return level >= maxOf(QUIETEST_VOICE, background + ABOVE_BACKGROUND)
    }

    companion object {
        const val QUIETEST_VOICE = 0.18f
        private const val ABOVE_BACKGROUND = 0.15f

        /** Au-delà, il parle déjà ou le bruit couvre sa voix : on préfère l'écouter. */
        private const val LOUDEST_BACKGROUND = 0.45f
        private const val FRAMES_PER_SLOT = 25
        private const val SLOTS = 6
    }
}
