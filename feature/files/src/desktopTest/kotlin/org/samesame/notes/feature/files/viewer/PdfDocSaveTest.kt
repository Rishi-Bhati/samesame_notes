package org.samesame.notes.feature.files.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.feature.files.viewer.PdfDocSave.Target

class PdfDocSaveTest {
    @Test fun aWritableGrantSavesInPlaceAndOffersSaveAs() {
        assertThat(PdfDocSave.targets(true)).containsExactly(Target.InPlace, Target.SaveAs).inOrder()
    }

    @Test fun aReadOnlyGrantOnlyOffersSaveAs() {
        assertThat(PdfDocSave.targets(false)).containsExactly(Target.SaveAs)
    }

    @Test fun theCopyNameKeepsTheTitleAndIsAlwaysAPdf() {
        assertThat(PdfDocSave.saveAsName("Report.pdf")).isEqualTo("Report (annotated).pdf")
        assertThat(PdfDocSave.saveAsName(" Scan 1.PDF ")).isEqualTo("Scan 1 (annotated).pdf")
        assertThat(PdfDocSave.saveAsName("notes")).isEqualTo("notes (annotated).pdf")
        assertThat(PdfDocSave.saveAsName(null)).isEqualTo("Document (annotated).pdf")
        assertThat(PdfDocSave.saveAsName("  ")).isEqualTo("Document (annotated).pdf")
        assertThat(PdfDocSave.saveAsName(".pdf")).isEqualTo("Document (annotated).pdf")
    }
}
