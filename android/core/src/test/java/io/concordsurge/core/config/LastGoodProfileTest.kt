package io.concordsurge.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LastGoodProfileTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun goesBackToTheSavedProfileButNeverRetriesTheOneThatFailed() {
        val file = File(folder.root, "last_good.json")
        assertNull(LastGoodProfile.fallbackFor(file, "rules: [[["))

        val good = LastGoodProfile("id-1", "机场.yaml", "mode: rule\n# \"注释\"\n")
        good.save(file)
        assertEquals(good, LastGoodProfile.fallbackFor(file, "rules: [[["))
        assertNull(LastGoodProfile.fallbackFor(file, good.yaml))
    }

    @Test
    fun aDamagedFileCountsAsNothingSaved() {
        val file = File(folder.root, "last_good.json").apply { writeText("{\"name\":") }
        assertNull(LastGoodProfile.load(file))
    }
}
