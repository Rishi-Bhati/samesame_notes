package org.samesame.notes.feature.files.viewer

/**
 * Where the annotated copy of a PDF opened from another app goes (pure, JVM-tested). The original is only overwritten
 * when the sender's URI grant allows writing; otherwise the user picks a place ("Save as").
 */
object PdfDocSave {
    enum class Target { InPlace, SaveAs }

    /** The choices the viewer menu offers: Save (in place) first when the grant allows it, then Save as. */
    fun targets(writeGranted: Boolean): List<Target> =
        if (writeGranted) listOf(Target.InPlace, Target.SaveAs) else listOf(Target.SaveAs)

    /** The suggested file name of a copy: "Report.pdf" becomes "Report (annotated).pdf"; no name gives "Document (annotated).pdf". */
    fun saveAsName(displayName: String?): String {
        val base = displayName?.trim().orEmpty().replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").trim()
        return (base.ifEmpty { "Document" }) + " (annotated).pdf"
    }
}
