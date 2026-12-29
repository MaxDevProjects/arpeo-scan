// Port en Kotlin de homr/music_xml/model.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine.musicxml

// Modèle de partition (port de homr/music_xml/model.py). Les temps sont en divisions depuis le début de la mesure.

internal data class Pitch(val step: Char, val octave: String, val alter: Int?)

internal data class Slur(val type: String, val number: Int)

internal sealed class Item {
    open val time: Int = 0
}

/** Élément écrit dans `<attributes>`. */
internal sealed class Attribute : Item()

internal class Clef(val staff: Int, val sign: Char, val line: Char, val octaveChange: Int, override val time: Int) : Attribute()
internal class Key(val fifths: Int, override val time: Int) : Attribute()
internal class Time(val beats: String, val beatType: String, override val time: Int = 0) : Attribute()
internal class MultipleRest(val measures: Int, override val time: Int) : Attribute()
internal class StaffDetails(val staff: Int, val isPrinted: Boolean, override val time: Int) : Attribute()

internal class Dynamics(val staff: Int, val marks: List<Pair<String, String?>>, override val time: Int) : Item()
internal class OctaveShift(val staff: Int, val type: String, val placement: String, override val time: Int) : Item()
internal class NewSystem(override val time: Int) : Item()

internal class Barline(val location: String) : Item() {
    var style: String? = null
    var ending: Pair<String, Int>? = null
    var repeat: String? = null
}

internal class Note(val staff: Int, var voice: Int) : Item() {
    var pitch: Pitch? = null
    var isChord = false
    var isGrace = false
    var isMeasureRest = false
    var duration: Int? = null
    var type: String? = null
    var dots = 0
    var accidental: String? = null
    var timeModification: Pair<Int, Int>? = null
    var position: String? = null
    var beamState: String? = null
    val beams = mutableListOf<Pair<Int, String>>()
    var stem: String? = null
    var hasTremolo = false
    val ties = mutableListOf<String>()
    val direct = mutableListOf<String>()
    val tuplets = mutableListOf<String>()
    val articulations = mutableListOf<String>()
    val ornaments = mutableListOf<String>()
    val slurs = mutableListOf<Slur>()
    var start = 0

    override val time get() = start
    val end get() = start + (duration ?: 0)
    val isRest get() = pitch == null
    val isSecondVoice get() = position.orEmpty().endsWith("2")
}

internal class Measure(val number: Int, val isRestFiller: Boolean = false) {
    val items = mutableListOf<Item>()

    fun notes() = items.filterIsInstance<Note>()
    fun hasNotes() = items.any { it is Note }
    fun end() = notes().maxOfOrNull { it.end } ?: 0

    fun chords(): List<List<Note>> {
        val result = mutableListOf<MutableList<Note>>()
        for (note in notes()) if (note.isChord && result.isNotEmpty()) result.last() += note else result += mutableListOf(note)
        return result
    }

    fun barline(location: String): Barline =
        items.firstOrNull { it is Barline && it.location == location } as Barline? ?: Barline(location).also { items += it }
}

internal class Part(val hasTwoStaves: Boolean) {
    val measures = mutableListOf<Measure>()

    /** Divisions par noire. */
    var divisions = 0
    val staves get() = if (hasTwoStaves) 1..2 else 1..1
}

internal fun xmlVoice(staff: Int, layer: Int) = (staff - 1) * 4 + layer + 1
