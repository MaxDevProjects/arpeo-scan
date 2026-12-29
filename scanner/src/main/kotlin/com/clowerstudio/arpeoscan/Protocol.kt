package com.clowerstudio.arpeoscan

/** Les messages échangés avec l'application qui demande une lecture. docs/PROTOCOLE.md les décrit. */
internal object Protocol {
    // --- Demandes
    const val READ_TEXT = 1
    const val FIND_STAVES = 2
    const val READ_MUSIC = 3
    const val CANCEL = 4

    /** Les images, des ParcelFileDescriptor ouverts en lecture. */
    const val PAGES = "pages"

    /** Le ParcelFileDescriptor où écrire le résultat en JSON. */
    const val RESULT = "result"

    /** Lire le texte même si la page montre une portée. */
    const val EVEN_WITH_STAVES = "evenWithStaves"

    /** Lire les pages comme des portées, même si elles semblent montrer des tablatures. */
    const val AS_NOTATION = "asNotation"

    // --- Réponses
    const val PROGRESS = 10
    const val DONE = 11
    const val FAILED = 12

    const val PAGE = "page"
    const val STEP = "step"
    const val DONE_PART = "progress"
    const val HAS_STAVES = "hasStaves"
    const val REASON = "reason"
    const val MESSAGE = "message"

    // --- Causes d'un échec
    const val NO_STAFF = "NO_STAFF"
    const val CANCELLED = "CANCELLED"
    const val OUT_OF_MEMORY = "OUT_OF_MEMORY"
    const val ERROR = "ERROR"
}
