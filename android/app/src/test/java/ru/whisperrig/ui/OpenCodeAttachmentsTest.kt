package ru.whisperrig.ui

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeAttachmentsTest {
    @Test
    fun `cleanup removes only stale camera photos`() {
        val dir = Files.createTempDirectory("oc-cache-test").toFile()
        try {
            val now = 1_000_000_000_000L
            val stale = File(dir, "photo-1.jpg").apply { writeText("old") }
            stale.setLastModified(now - 48 * 60 * 60 * 1000L)
            val fresh = File(dir, "photo-2.jpg").apply { writeText("new") }
            fresh.setLastModified(now - 60_000L)
            val other = File(dir, "photo-notes.txt").apply { writeText("keep") }
            other.setLastModified(0L)

            cleanupOcCameraDir(dir, nowMillis = now, maxAgeMillis = 24 * 60 * 60 * 1000L)

            assertFalse(stale.exists())
            assertTrue(fresh.exists())
            assertTrue(other.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
