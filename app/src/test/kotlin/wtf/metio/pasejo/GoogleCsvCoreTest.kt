// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.ImportRefusal
import wtf.metio.pasejo.core.LeftOutEntry
import wtf.metio.pasejo.core.LeftOutReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.RenamedEntry
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareAgreement

/** The preview, import and export of Google Password Manager's CSV through the core built for this computer. */
class GoogleCsvCoreTest {
    private val identity = softwareAgreement(generateSecret())
    private val file = StoreFile("personal", "content://personal", "Personal")

    /** The SHA-256 digest 0x00…0x1f, as Chrome writes a certificate hash in an app URL. */
    private val hash = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

    private val export = """
        name,url,username,password,note
        bank.example,https://bank.example/login,me,new1,
        site,https://site.example,alice,a1,
        site,https://site.example,bob,b1,
        Mail,android://$hash@com.example.mail/,me,m1,
        empty,https://empty.example,me,,
        """.trimIndent().toByteArray()

    /** Documents as bytes, since a store file is binary. */
    private class Documents : StoreDocuments {
        val bytes = HashMap<String, ByteArray>()
        override fun read(uri: String) = bytes[uri] ?: throw java.io.FileNotFoundException(uri)
        override fun write(uri: String, bytes: ByteArray) {
            this.bytes[uri] = bytes
        }
        override fun release(uri: String) = Unit
        override fun delete(uri: String) {
            bytes.remove(uri)
        }
    }

    /** A store file holding `bank.example`, open in a real core behind the app's source. */
    private fun source(): Pair<FileSource, Documents> {
        val documents = Documents()
        val source = FileSource(FileStores(), FakeStoreFileList(), documents)
        source.create(file, "Pixel", identity)
        source.setSecret(file.id, "bank.example", "old")
        assertEquals(SaveResult.Saved, source.save(file.id, null))
        return source to documents
    }

    @Test
    fun thePreviewNamesCollisionsSharedNamesAppsAndWhatIsLeftOut() {
        val (source, _) = source()
        val preview = source.previewGoogleCsv(file.id, export)
        assertEquals(listOf("bank.example", "site/alice", "site/bob", "Mail"), preview.names)
        assertEquals(listOf("bank.example"), preview.existing)
        assertEquals(
            listOf(RenamedEntry(3u, "site", "site/alice"), RenamedEntry(4u, "site", "site/bob")),
            preview.renamed,
        )
        assertEquals(listOf(LeftOutEntry(6u, "empty", LeftOutReason.MISSING_PASSWORD)), preview.leftOut)
        assertEquals(1u, preview.apps)
        assertTrue(!source.edited(file.id))
    }

    @Test
    fun anImportIsSavedAsAnEditAndFillsTheAppItNames() {
        val (source, documents) = source()
        val outcome = source.importGoogleCsv(file.id, export, false)
        assertEquals(listOf("bank.example"), outcome.kept)
        assertEquals(SaveResult.Saved, source.save(file.id, null))

        val reader = FileStores()
        reader.open(file.id, file.label, documents.bytes.getValue(file.uri), identity)
        assertEquals("old", reader.reveal(file.id, "bank.example"))
        val mail = reader.reveal(file.id, "Mail")
        assertTrue(mail, mail.startsWith("m1\nusername: me\nurl: androidapp://com.example.mail\nandroid-cert: 00:01:02:03:"))
    }

    @Test
    fun aFileWithoutGooglesColumnsIsRefusedWithTheColumn() {
        val (source, _) = source()
        try {
            source.previewGoogleCsv(file.id, "name,url,password\nx,https://x.example,pw\n".toByteArray())
            fail("previewed a file without a username column")
        } catch (error: MobileException.Import) {
            assertEquals(ImportRefusal.MissingColumn("username"), error.refusal)
        }
    }

    @Test
    fun theExportHoldsWhatGoogleImports() {
        val (source, _) = source()
        source.setSecret(file.id, "shop", "s1\nusername: me\nurl: https://shop.example")
        val export = source.exportGoogleCsv(file.id)
        assertEquals("name,url,username,password,note\nbank.example,,,old,\nshop,https://shop.example,me,s1,\n", export.csv)
        assertEquals(listOf("bank.example"), export.withoutUrl)
    }
}
