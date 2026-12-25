package com.clowerstudio.arpeoscan.engine.tab

// Ce que l'œil lit sur une tablature imprimée, sans en déduire encore le rythme. Les abscisses sont en interlignes.

/** [fret] est nul pour une corde étouffée. Entre parenthèses, une note est tenue ou à peine jouée. */
class ScannedNote(val string: Int, val fret: Int?, val inBrackets: Boolean = false)

/** La hampe au-dessus ou en dessous d'un accord. [values] : la probabilité de ne rien voir, puis d'une ronde, d'une blanche... */
class ScannedStem(val values: FloatArray, val dot: Float = 0f, val tuplet: Float = 0f) {
    val isPresent get() = values[0] < 0.5f

    companion object {
        val NONE = ScannedStem(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 0f))
    }
}

class ScannedEvent(val x: Double, val notes: List<ScannedNote>, val up: ScannedStem = ScannedStem.NONE, val down: ScannedStem = ScannedStem.NONE)

/** [type] : 0 pour une pause, 1 pour une demi-pause, 2 pour un soupir... */
class ScannedRest(val x: Double, val type: Int, val isDotted: Boolean)

class ScannedBar(val x: Double, val kind: Kind) {
    enum class Kind { SINGLE, DOUBLE, END, REPEAT_START, REPEAT_END, REPEAT_BOTH }
}

class ScannedTime(val x: Double, val beats: Int, val beatType: Int)

/** Une ligne de tablature. */
class ScannedSystem(val events: List<ScannedEvent>, val rests: List<ScannedRest>, val bars: List<ScannedBar>, val times: List<ScannedTime>)
