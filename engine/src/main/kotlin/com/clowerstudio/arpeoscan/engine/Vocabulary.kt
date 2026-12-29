// Port en Kotlin de homr/transformer/vocabulary.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

/** Vocabulaire du transformer (port de homr/transformer/vocabulary.py). L'ordre des jetons est celui du modèle. */
internal const val NONOTE = "."
internal const val EMPTY = "_"
internal const val OCTAVE_SHIFT_STOP = "octaveShiftStop"

private val DYNAMICS = listOf(
    "pppp", "ppp", "pp", "p", "mp", "mf", "f", "ff", "fff", "sfz", "sffz", "fp", "sf", "fz", "rf", "rfz", "sfp", "empty",
)
private val DYNAMICS_MODIFIER = listOf(
    "piu", "dolce", "poco", "espress", "subito", "atempo", "leggiero", "pocopiu", "sempre",
)

internal object Vocabulary {
    val rhythm: List<String> = buildList {
        addAll(listOf("PAD", "BOS", "EOS", "chord", "barline", "doublebarline", "bolddoublebarline"))
        addAll(listOf("repeatStart", "repeatEnd", "repeatEndStart", "voltaStart", "voltaStop", "voltaDiscontinue"))
        (3..5).forEach { add("clef_F$it") }
        (1..5).forEach { add("clef_C$it") }
        (1..2).forEach { add("clef_G$it") }
        add("clef_TAB5")
        (-7..7).forEach { add("keySignature_$it") }
        listOf(1, 2, 3, 4, 6, 8, 12, 16, 32, 48).forEach { add("timeSignature/$it") }
        (2..10).forEach { add("rest_${it}m") }
        val base = listOf(0, 1, 2, 3, 4, 5, 6, 8, 10, 12, 16, 32, 64, 128)
        val kern = base.flatMap { d -> listOf("", "G").flatMap { g -> listOf("", ".", "..").map { "$d$g$it" } } }
        val irregular = listOf(7, 11, 13, 18, 20, 21, 22, 24, 26, 28, 30, 34, 36, 40, 48, 56, 96)
        for (kind in listOf("note", "rest")) {
            kern.forEach { add("${kind}_$it") }
            irregular.forEach { add("${kind}_$it") }
        }
        DYNAMICS.forEach { add("dynamic_$it") }
        addAll(listOf("clef_G2_8vb", "clef_G2_8va", "clef_F4_8vb", "clef_F4_8va"))
        addAll(listOf("octaveShift_8va", "octaveShift_8vb", OCTAVE_SHIFT_STOP))
    }

    val lift = listOf(NONOTE, EMPTY, "#", "##", "N", "b", "bb")
    val position = listOf(NONOTE, "upper", "upper2", "lower", "lower2")

    val pitch: List<String> = buildList {
        add(NONOTE)
        add(EMPTY)
        addAll((0..9).flatMap { o -> listOf("C", "D", "E", "F", "G", "A", "B").map { "$it$o" } }.reversed())
    }

    val slur: List<String> = buildList {
        val slurs = listOf("slurStart_slurStop", "slurStart", "slurStop")
        add(NONOTE)
        add(EMPTY)
        addAll(slurs)
        for (beam in BEAMS) {
            add(beam)
            slurs.forEach { add("${beam}_$it") }
        }
    }

    val articulation: List<String> = buildList {
        add(NONOTE)
        add(EMPTY)
        addAll(
            """
            accent accent_accentStrong accent_arpeggiate accent_arpeggiate_fermata accent_arpeggiate_staccato
            accent_arpeggiate_tenuto accent_breathMark accent_breathMark_fermata accent_fermata
            accent_fermata_tremolo accent_staccatissimo accent_staccato accent_staccato_tenuto
            accent_staccato_tremolo accent_staccato_trill accent_tenuto accent_tremolo accent_trill accentStrong
            accentStrong_arpeggiate accentStrong_arpeggiate_fermata accentStrong_arpeggiate_staccato
            accentStrong_arpeggiate_tenuto accentStrong_breathMark accentStrong_breathMark_fermata
            accentStrong_fermata accentStrong_fermata_tremolo accentStrong_staccatissimo accentStrong_staccato
            accentStrong_staccato_tenuto accentStrong_staccato_tremolo accentStrong_staccato_trill
            accentStrong_tenuto accentStrong_tremolo accentStrong_trill arpeggiate arpeggiate_breathMark
            arpeggiate_fermata arpeggiate_fermata_staccato arpeggiate_fermata_tenuto arpeggiate_staccatissimo
            arpeggiate_staccatissimo_staccato arpeggiate_staccato arpeggiate_staccato_tenuto arpeggiate_tenuto
            arpeggiate_tremolo arpeggiate_trill breathMark breathMark_fermata breathMark_fermata_tenuto
            breathMark_staccato breathMark_tenuto breathMark_tremolo breathMark_trill fermata fermata_staccato
            fermata_tenuto fermata_tremolo fermata_trill fermata_turn mordent staccatissimo staccatissimo_staccato
            staccatissimo_staccato_tenuto staccatissimo_staccato_tenuto_trill staccatissimo_tenuto staccato
            staccato_tenuto staccato_tremolo staccato_trill staccato_turn tenuto tenuto_tremolo tenuto_trill
            tremolo trill trill_turn turn
            """.trim().split(Regex("\\s+")),
        )
        DYNAMICS_MODIFIER.forEach { add("dynamic_$it") }
        addAll(
            listOf(
                "accent_accentStrong_tremolo", "accent_arpeggiate_staccatissimo", "accent_fermata_trill",
                "fermata_mordent_staccato_trill", "fermata_staccatissimo", "mordent_staccato", "mordent_trill",
            ),
        )
    }
}

internal val BEAMS = listOf("beamStart", "beamContinue", "beamStop")

internal fun octavesOfClef(clef: String) = when {
    clef.endsWith("_8vb") -> -1
    clef.endsWith("_8va") -> 1
    else -> 0
}

internal fun octavesOfShift(shift: String) = when (shift) {
    "octaveShift_8va" -> 1
    "octaveShift_8vb" -> -1
    else -> 0
}

internal fun transposeOctaves(pitch: String, octaves: Int): String =
    if (octaves == 0 || pitch.length != 2 || !pitch[1].isDigit()) pitch else "${pitch[0]}${pitch[1].digitToInt() + octaves}"

internal fun isLowerPosition(position: String) = position.startsWith("lower")

/** Sépare la branche « slur » du modèle en (liaison, ligature). */
internal fun splitSlurAndBeam(value: String): Pair<String, String> {
    if (value == NONOTE || value == EMPTY) return value to EMPTY
    val (beams, slurs) = value.split("_").partition { it in BEAMS }
    return slurs.joinToString("_").ifEmpty { EMPTY } to (beams.firstOrNull() ?: EMPTY)
}

internal class SymbolDuration(base: Fraction, val dots: Int, actual: Int, normal: Int, val kern: Int) {
    private val ratio = Fraction.of(actual, normal)
    val actualNotes = ratio.num.toInt()
    val normalNotes = ratio.den.toInt()

    /** Durée relative à la ronde. */
    val fraction: Fraction = run {
        var duration = base
        var add = base / 2
        repeat(dots) {
            duration += add
            add /= 2
        }
        if (actualNotes != normalNotes) duration *= Fraction.of(normalNotes, actualNotes)
        duration
    }

    companion object {
        fun ofKern(kern: String): SymbolDuration {
            if (kern.endsWith("m")) return SymbolDuration(Fraction.ONE, 0, 1, 1, 4)
            val digits = kern.takeWhile { it.isDigit() }
            val base = if (digits.isEmpty()) 4 else digits.toInt()
            val dots = kern.drop(digits.length).count { it == '.' }
            if ('G' in kern) return SymbolDuration(Fraction.ZERO, dots, 1, 1, base)
            if (base == 0) return SymbolDuration(Fraction.ONE, dots, 1, 1, base)
            if (base and (base - 1) == 0) return SymbolDuration(Fraction.of(1, base), dots, 1, 1, base)
            val normal = Integer.highestOneBit(base)
            return SymbolDuration(Fraction.of(1, normal), dots, base, normal, normal)
        }
    }
}

/** Où est une note sur l'image d'origine, et dans quelle mesure on l'a rangée : -1 si elle n'est dans aucune. */
internal class PagePlace(val at: Pt) {
    var measure = -1
}

/** Un symbole musical, réparti sur les branches du décodeur. */
internal class EncodedSymbol(
    var rhythm: String,
    var pitch: String = NONOTE,
    var lift: String = NONOTE,
    var articulation: String = NONOTE,
    var slur: String = NONOTE,
    var position: String = NONOTE,
    /** Centre d'attention du transformer sur l'image de la portée : approximatif. */
    val coordinates: Pt? = null,
) {
    var imageCoordinates: PagePlace? = null
    private var cachedDuration: SymbolDuration? = null

    fun copy(rhythm: String = this.rhythm, position: String = this.position, keepDuration: Boolean = true) =
        EncodedSymbol(rhythm, pitch, lift, articulation, slur, position, coordinates).also {
            it.imageCoordinates = imageCoordinates
            if (keepDuration) it.cachedDuration = cachedDuration
        }

    val isTimed get() = rhythm.startsWith("note") || rhythm.startsWith("rest")

    fun duration(): SymbolDuration {
        cachedDuration?.let { return it }
        if (!isTimed) return SymbolDuration(Fraction.ZERO, 0, 1, 1, 1)
        return SymbolDuration.ofKern(rhythm.split("_")[1]).also { cachedDuration = it }
    }

    fun removeTuplet(): EncodedSymbol {
        val match = TUPLET.find(rhythm) ?: return this
        val (kind, number, rest) = match.destructured
        if (rest == "m") return this
        val d = number.toInt()
        val plain = when {
            d % 3 == 0 -> d / 3 * 2
            d % 5 == 0 -> d / 5 * 4
            d % 7 == 0 -> d / 7 * 4
            else -> return this
        }
        return copy(rhythm = "${kind}_$plain$rest", keepDuration = false)
    }

    fun toUpperPosition() =
        if (!isLowerPosition(position)) this else copy(position = position.replace("lower", "upper"))

    override fun toString() = "$rhythm $pitch $lift $articulation $slur $position"

    private companion object {
        val TUPLET = Regex("^(note|rest)_(\\d+)(.*)")
    }
}

private typealias Chord = List<EncodedSymbol>

private fun groupIntoChords(symbols: List<EncodedSymbol>): List<Chord> {
    val chords = mutableListOf<MutableList<EncodedSymbol>>()
    var inChord = false
    for (symbol in symbols) {
        if (symbol.rhythm == "chord") {
            inChord = true
        } else if (inChord && chords.isNotEmpty()) {
            chords.last().add(symbol)
            inChord = false
        } else {
            chords.add(mutableListOf(symbol))
        }
    }
    return chords
}

/** Accords triés comme en Python (ordre décroissant de leur texte). */
internal fun sortTokenChords(symbols: List<EncodedSymbol>): List<List<EncodedSymbol>> =
    groupIntoChords(symbols).map { chord -> chord.sortedByDescending { it.toString() } }

private fun durationOfMeasure(measure: List<Chord>): Fraction = measure.map { chord ->
    chord.filter { it.isTimed }.map { it.duration().fraction }.filter { it > Fraction.ZERO }.minOrNull() ?: Fraction.ZERO
}.sumFractions()

private fun groupIntoMeasures(chords: List<Chord>): List<List<Chord>> {
    val measures = mutableListOf<List<Chord>>()
    var current = mutableListOf<Chord>()
    for (chord in chords) {
        current.add(chord)
        if (chord.isNotEmpty() && ("barline" in chord[0].rhythm || "repeat" in chord[0].rhythm)) {
            measures.add(current)
            current = mutableListOf()
        }
    }
    if (current.isNotEmpty()) measures.add(current)
    return measures
}

/** Le transformer voit trop de n-olets : on les retire des mesures trop courtes. */
private fun fixOverEagerTuplets(chords: List<Chord>): List<Chord> {
    val measures = groupIntoMeasures(chords)
    val durations = measures.map(::durationOfMeasure)
    val typical = if (durations.isEmpty()) Fraction.ZERO else durations.sorted()[durations.size / 2]
    return measures.flatMapIndexed { i, measure ->
        if (durations[i] < typical) measure.map { chord -> chord.map { it.removeTuplet() } } else measure
    }
}

private fun onlyKeepLowerStaffIfThereIsAClef(chords: List<Chord>): List<Chord> {
    var hasLowerClef = false
    var lineStart = 0
    return chords.mapIndexed { i, chord ->
        if (chord.any { it.rhythm == "newline" }) {
            hasLowerClef = false
            lineStart = i + 1
        }
        chord.map { symbol ->
            if (!hasLowerClef && i - lineStart < 5 && symbol.rhythm.startsWith("clef") && isLowerPosition(symbol.position)) {
                hasLowerClef = true
            }
            if (hasLowerClef) symbol else symbol.toUpperPosition()
        }
    }
}

private fun removeDuplicatedPitches(chord: Chord): Chord {
    if (chord.size <= 1 || !chord[0].isTimed) return chord
    return chord.distinctBy { it.pitch + " " + it.position }
}

private fun removeRedundantSignatures(chords: List<Chord>): List<Chord> {
    var upper = ""
    var lower = ""
    var key = ""
    var time = ""
    return chords.map { chord ->
        chord.filter { symbol ->
            val rhythm = symbol.rhythm
            when {
                rhythm.startsWith("clef") ->
                    if (!isLowerPosition(symbol.position)) (rhythm != upper).also { upper = rhythm }
                    else (rhythm != lower).also { lower = rhythm }
                rhythm.startsWith("keySignature") -> (rhythm != key).also { key = rhythm }
                rhythm.startsWith("timeSignature") -> (rhythm != time).also { time = rhythm }
                else -> true
            }
        }
    }
}

internal fun removeDuplicatedSymbols(symbols: List<EncodedSymbol>): List<EncodedSymbol> {
    var chords = fixOverEagerTuplets(groupIntoChords(symbols))
    chords = onlyKeepLowerStaffIfThereIsAClef(chords)
    chords = removeRedundantSignatures(chords.map(::removeDuplicatedPitches))
    return chords.flatMap { chord ->
        chord.flatMapIndexed { i, symbol -> if (i > 0) listOf(EncodedSymbol("chord"), symbol) else listOf(symbol) }
    }
}
