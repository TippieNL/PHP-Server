package nl.tippie.phpserver.core

import nl.tippie.phpserver.core.server.DocumentRoots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Device report: Apache returned 404 for "/" because a pre-existing htdocs had no index file. */
class DocumentRootsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun detectsMissingIndexInNonEmptyFolder() {
        val root = tmp.newFolder("htdocs")
        File(root, "project").mkdirs()
        File(root, "notes.txt").writeText("x")
        val s = DocumentRoots.inspect(root.path)
        assertTrue(s.exists); assertTrue(s.readable)
        assertNull(s.index)
        assertTrue(s.missingIndex)
        assertEquals(2, s.entryCount)
    }

    @Test fun findsIndexInConfiguredOrder() {
        val root = tmp.newFolder("site")
        File(root, "index.html").writeText("<h1>x</h1>")
        assertEquals("index.html", DocumentRoots.inspect(root.path).index)
        File(root, "index.php").writeText("<?php")
        assertEquals("index.php", DocumentRoots.inspect(root.path).index)
        assertFalse(DocumentRoots.inspect(root.path).missingIndex)
    }

    @Test fun starterPageNeverOverwritesExistingIndex() {
        val root = tmp.newFolder("own")
        File(root, "index.html").writeText("mine")
        assertTrue(DocumentRoots.createStarterPage(root.path).isFailure)
        assertEquals("mine", File(root, "index.html").readText())
        assertFalse(File(root, "index.php").exists())
    }

    @Test fun starterPageIsCreatedNextToExistingFiles() {
        val root = tmp.newFolder("kept")
        File(root, "app.php").writeText("keep")
        val created = DocumentRoots.createStarterPage(root.path).getOrThrow()
        assertEquals("index.php", created.name)
        assertEquals("keep", File(root, "app.php").readText())
        assertFalse(DocumentRoots.inspect(root.path).missingIndex)
    }

    @Test fun missingFolderIsReported() {
        val s = DocumentRoots.inspect(File(tmp.root, "nope").path)
        assertFalse(s.exists)
        assertFalse(s.missingIndex)
    }
}
