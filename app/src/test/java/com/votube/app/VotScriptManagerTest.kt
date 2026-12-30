package com.votube.app

import com.votube.app.bridge.VotScriptManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VotScriptManagerTest {

    @Test
    fun parsesVersionAndValidatesBundledVotAsset() {
        val assetFile = File("src/main/assets/vot-min.user.js")
        assertTrue("Bundled vot-min.user.js must exist", assetFile.exists())
        val content = assetFile.readText(Charsets.UTF_8)
        assertTrue("Bundled script must pass header validation", VotScriptManager.isValidVotScript(content))
        val windowsCopy = content.replace("\r\n", "\n").replace("\n", "\r\n")
        assertTrue(VotScriptManager.isValidVotScript(windowsCopy))
        val version = VotScriptManager.parseVersion(content)
        assertTrue("Version should look like semver, got: $version", Regex("""\d+\.\d+\.\d+""").matches(version))
    }

    @Test
    fun rejectsInvalidOrTruncatedScripts() {
        assertFalse(VotScriptManager.isValidVotScript("console.log('tiny')"))
        assertFalse(VotScriptManager.isValidVotScript("a".repeat(60_000)))
        assertEquals("unknown", VotScriptManager.parseVersion("// no version header here"))
    }
}
