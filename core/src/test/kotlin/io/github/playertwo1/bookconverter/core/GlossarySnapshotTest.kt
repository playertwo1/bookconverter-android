package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import org.junit.Assert.assertEquals
import org.junit.Test

class GlossarySnapshotTest {
  @Test
  fun snapshotRestoresLeadingHashAndMatchesTheSourceText() {
    val term = GlossaryTerm("#Capítulo", "Chapter", notes = "não incluir no trabalho")
    val snapshot = Glossary.serializeSnapshot(listOf(term))
    val restored = Glossary.parseSnapshot(snapshot)

    assertEquals("#Capítulo → Chapter", snapshot)
    assertEquals(listOf(GlossaryTerm("#Capítulo", "Chapter")), restored)
    assertEquals(restored, Glossary.matchTerms("Leia #Capítulo agora.", restored))
  }

  @Test
  fun oldSnapshotsKeepLiteralHashesAndIgnoreBlankLines() {
    val snapshot = "\n#Abertura → Opening\nC# → C sharp\nRank → Item #1\n"
    assertEquals(
      listOf(GlossaryTerm("#Abertura", "Opening"), GlossaryTerm("C#", "C sharp"), GlossaryTerm("Rank", "Item #1")),
      Glossary.parseSnapshot(snapshot),
    )
  }

  @Test
  fun desktopTxtStillIgnoresCommentLinesAndPreservesInlineNotes() {
    val content = "# Exemplo → não importar\nCapítulo → Chapter # título"
    val imported = Glossary.parseDesktopTxt(content)

    assertEquals(listOf(GlossaryTerm("Capítulo", "Chapter", notes = "título")), imported.terms)
    assertEquals(0, imported.skippedLines)
  }
}
