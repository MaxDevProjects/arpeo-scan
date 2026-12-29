package com.clowerstudio.arpeoscan

import android.content.Context
import java.io.File

/** Un réseau de neurones à télécharger. */
class ScanFile(val name: String, val bytes: Long, val sha256: String)

/**
 * Les réseaux de neurones dont [ScanService] a besoin : trop lourds pour l'application, ils se téléchargent une fois.
 * L'adresse est publique, sans compte ni chiffrement. Leur licence est dans LICENSE_WEIGHTS.md.
 */
object ScanData {
    /** Le commit de ce dépôt où prendre le dossier « donnees » : ce qu'une version de l'application télécharge ne change jamais. */
    private const val COMMIT = "771035f4e1e15a0ed80607b744d5c8ff9f59816d"
    const val ADDRESS = "https://raw.githubusercontent.com/MaxDevProjects/arpeo-scan/$COMMIT/donnees/"

    val files = listOf(
        ScanFile("segmentation.onnx", 28684285, "39b25346989149e3290b3e850ced82b2b89c43d7cd7397ae358a2b18d2a49bfb"),
        ScanFile("encoder.onnx", 26491321, "6577661a8aa9f5698bc694e6540507c44d87b18af324cf9b78c9730641f1956c"),
        ScanFile("decoder.onnx", 47288057, "c905a84bb6cffd5e42cf2b8dfad3b5073ebe8a6e581a64edfbb12edaa996b8d5"),
        ScanFile("staff_relations.onnx", 792519, "412a01f794b57b88bec342ecf2e651ea7587e4fde0b94bcce2bc67bc1e35224b"),
        ScanFile("staff_pieces.onnx", 695093, "a8108c88763b04d894c2e2a7ac700a6cd12df15566bfb22a4efbae2011925f8e"),
        ScanFile("numbers.onnx", 7119799, "8ce3fd7582cd8e1b58b72aa655434c52c01bc827eb3edb7100feac9aad86bc1b"),
        ScanFile("text_lines.onnx", 5063339, "26da2d46801ffd0e2adeba125632df18fca5e6110e493e53c82df6cd91a80bbe"),
        ScanFile("text.onnx", 10743731, "1362f5f2eca31a4738f6305bc761cf12ee1f79817f1b6d3348cdafdb9f3be1ee"),
    )

    /** Tout ce qu'il y a à télécharger, en octets. */
    val bytes = files.sumOf { it.bytes }

    /** Hors des sauvegardes d'Android : tout se retélécharge. */
    fun folder(context: Context) = File(context.noBackupFilesDir, "arpeo-scan")

    /** Vrai si tout est là. Un fichier ne prend son nom qu'une fois vérifié : sa taille suffit. */
    fun isReady(context: Context) = download(context).isReady

    /** Un fichier déjà commencé reprend là où il en était. */
    fun download(context: Context) = ScanDownload(files, ADDRESS, folder(context))

    /** Rend sa place au téléphone. */
    fun delete(context: Context) = folder(context).deleteRecursively()
}
