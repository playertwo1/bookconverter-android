package io.github.playertwo1.bookconverter.core.epub

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubMetadataExtractionTest {

    private fun buildEpub(
        opfContent: String,
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(opfContent.toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write(
                """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Capítulo um com texto legível.</p></body></html>""".toByteArray(),
            )
            zip.closeEntry()

            for ((path, bytes) in extraEntries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    @Test
    fun epub3ExtractsCoauthorsExcludingNonAuthorsSeriesPositionMetadataAndCover() {
        val coverBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val opf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
                <dc:identifier id="uid">urn:isbn:9780441172719</dc:identifier>
                <dc:title>Duna</dc:title>
                <dc:creator id="c1">Frank Herbert</dc:creator>
                <meta refines="#c1" property="role" scheme="marc:relators">aut</meta>
                <dc:creator id="c2">Kevin J. Anderson</dc:creator>
                <dc:creator id="c3">Editor Fulano</dc:creator>
                <meta refines="#c3" property="role">edt</meta>
                <dc:creator id="c4">Tradutor Beltrano</dc:creator>
                <meta refines="#c4" property="role">trl</meta>
                <dc:language>en</dc:language>
                <dc:publisher>Chilton Books</dc:publisher>
                <dc:date opf:event="modification">2020-01-01</dc:date>
                <dc:date opf:event="publication">1965-08-01</dc:date>
                <dc:description>&lt;p&gt;Um clássico de &lt;b&gt;ficção&lt;/b&gt;.&lt;/p&gt;&lt;script&gt;alert('xss')&lt;/script&gt;</dc:description>
                <meta property="belongs-to-collection" id="col1">Crônicas de Duna</meta>
                <meta refines="#col1" property="collection-type">series</meta>
                <meta refines="#col1" property="group-position">1</meta>
                <meta property="belongs-to-collection" id="col2">Coleção Clássicos</meta>
                <meta refines="#col2" property="collection-type">set</meta>
                <meta refines="#col2" property="group-position">42</meta>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="cov" href="images/cover.png" media-type="image/png" properties="cover-image"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val epub = Epub.read(buildEpub(opf, mapOf("OEBPS/images/cover.png" to coverBytes)))
        assertEquals("Duna", epub.title)
        assertEquals(listOf("Frank Herbert", "Kevin J. Anderson"), epub.authors)
        assertEquals("Frank Herbert", epub.author)
        assertEquals("Chilton Books", epub.publisher)
        assertEquals("1965-08-01", epub.publishedDate)
        assertEquals("Um clássico de ficção.", epub.description)
        assertEquals("9780441172719", epub.isbn)
        assertEquals("Crônicas de Duna", epub.series)
        assertEquals("1", epub.seriesPosition)
        assertFalse(epub.hasAmbiguousSeries)
        assertEquals("OEBPS/images/cover.png", epub.coverEntryPath)
        assertArrayEquals(coverBytes, epub.readCoverBytes())
    }

    @Test
    fun epub3NeverCombinesGroupPositionFromDifferentCollection() {
        val opf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">id-1</dc:identifier>
                <dc:title>Fundação</dc:title>
                <meta property="belongs-to-collection" id="series1">Ciclo da Fundação</meta>
                <meta refines="#series1" property="collection-type">series</meta>
                <meta property="belongs-to-collection" id="set1">Box Sci-Fi</meta>
                <meta refines="#set1" property="collection-type">set</meta>
                <meta refines="#set1" property="group-position">7</meta>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val epub = Epub.read(buildEpub(opf))
        assertEquals("Ciclo da Fundação", epub.series)
        assertNull(epub.seriesPosition)
        assertFalse(epub.hasAmbiguousSeries)
    }

    @Test
    fun epub2ExtractsOpfRoleCalibreSeriesAndCoverMeta() {
        val coverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8)
        val opf = """
            <package version="2.0" xmlns="http://www.idpf.org/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/opf">
                <dc:identifier id="uid">id-2</dc:identifier>
                <dc:title>O Hobbit</dc:title>
                <dc:creator opf:role="ill">Alan Lee</dc:creator>
                <dc:creator opf:role="aut">J. R. R. Tolkien</dc:creator>
                <dc:publisher>HarperCollins</dc:publisher>
                <dc:date>1937</dc:date>
                <dc:description>Uma aventura na Terra-média.</dc:description>
                <meta name="calibre:series" content="Terra-média"/>
                <meta name="calibre:series_index" content="0.5"/>
                <meta name="cover" content="cover-id"/>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="cover-id" href="cover.jpg" media-type="image/jpeg"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val epub = Epub.read(buildEpub(opf, mapOf("OEBPS/cover.jpg" to coverBytes)))
        assertEquals(listOf("J. R. R. Tolkien"), epub.authors)
        assertEquals("J. R. R. Tolkien", epub.author)
        assertEquals("HarperCollins", epub.publisher)
        assertEquals("1937", epub.publishedDate)
        assertEquals("Uma aventura na Terra-média.", epub.description)
        assertEquals("Terra-média", epub.series)
        assertEquals("0.5", epub.seriesPosition)
        assertFalse(epub.hasAmbiguousSeries)
        assertEquals("OEBPS/cover.jpg", epub.coverEntryPath)
        assertArrayEquals(coverBytes, epub.readCoverBytes())
    }

    @Test
    fun conflictingSeriesMarksHasAmbiguousSeriesAndClearsSeriesFields() {
        val opf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">id-3</dc:identifier>
                <dc:title>Livro Conflitante</dc:title>
                <meta property="belongs-to-collection" id="c1">Série Alfa</meta>
                <meta refines="#c1" property="collection-type">series</meta>
                <meta refines="#c1" property="group-position">1</meta>
                <meta name="calibre:series" content="Série Beta"/>
                <meta name="calibre:series_index" content="2"/>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val epub = Epub.read(buildEpub(opf))
        assertTrue(epub.hasAmbiguousSeries)
        assertNull(epub.series)
        assertNull(epub.seriesPosition)
    }

    @Test
    fun coverTraversalAndMaxBytesAreRejectedSafely() {
        val bigCover = ByteArray(1024) { 1 }
        val traversalOpf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">id-4</dc:identifier>
                <dc:title>Capa Insegura</dc:title>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="cov" href="../../outside.png" media-type="image/png" properties="cover-image"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val traversalEpub = Epub.read(buildEpub(traversalOpf, mapOf("outside.png" to bigCover)))
        assertNull(traversalEpub.coverEntryPath)
        assertNull(traversalEpub.readCoverBytes())

        val validOpf = """
            <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">id-5</dc:identifier>
                <dc:title>Capa Grande</dc:title>
              </metadata>
              <manifest>
                <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="cov" href="cover.png" media-type="image/png" properties="cover-image"/>
              </manifest>
              <spine><itemref idref="ch1"/></spine>
            </package>
        """.trimIndent()

        val bigEpub = Epub.read(buildEpub(validOpf, mapOf("OEBPS/cover.png" to bigCover)))
        assertEquals("OEBPS/cover.png", bigEpub.coverEntryPath)
        assertNull(bigEpub.readCoverBytes(maxBytes = 512))
    }
}
