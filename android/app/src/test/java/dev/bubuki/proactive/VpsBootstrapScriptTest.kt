package dev.bubuki.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpsBootstrapScriptTest {
    @Test
    fun defaultRepoPointsToPublicRepository() {
        val params = VpsDeployParams(
            host = "1.2.3.4",
            apiBaseUrl = "https://api.mistral.ai/v1",
            apiKey = "test-key",
            defaultModel = "deepseek-v4-1-flash-1017"
        )
        assertEquals("https://github.com/uiwcvb/pulse-agent.git", params.repoUrl)
    }

    @Test
    fun allSshHeredocDelimitersAreAtColumnZeroAndDesktopPathsValid() {
        val scripts = listOf(
            VpsBootstrapEngine.buildPreflightScript(""),
            VpsBootstrapEngine.buildPkgInstallScript("", true),
            VpsBootstrapEngine.buildCloneAndVenvScript("", "aHR0cHM6Ly9naXRodWIuY29tL3Vpd2N2Yi9wdWxzZS1hZ2VudC5naXQ="),
            VpsBootstrapEngine.buildHubStartScript("", "aHR0cDovLzEyNy4wLjAuMS9wcm9hY3RpdmUtYWdlbnQ=", "MTI3LjAuMC4x"),
            VpsBootstrapEngine.buildCloudDesktopScript(""),
            VpsBootstrapEngine.buildConfigSyncScript("", "e30=", true)
        )
        val delimiters = setOf("REMOTE_CLONE", "REMOTE_HUB", "REMOTE_DESKTOP", "UNIT", "NGINX", "PY")
        for (sc in scripts) {
            for (line in sc.lines()) {
                val trimmed = line.trim()
                if (trimmed in delimiters) {
                    assertEquals("Heredoc delimiter '$trimmed' must be at column 0", trimmed, line)
                }
            }
        }
        val desktopSc = scripts[4]
        assertTrue("Must copy core/tool_schemas.py for cloud_os", desktopSc.contains("tool_schemas.py"))
        assertTrue("computer-token must live in cloud-computer dir", desktopSc.contains("/opt/proactive-agent/cloud-computer/computer-token"))
        assertFalse("computer-token must not live inside chmod-700 data dir", desktopSc.contains("/opt/proactive-agent/data/computer-token"))
    }

    @Test
    fun parseModelIdsOrdersChatModelsBeforeEmbeddingsAndDeduplicates() {
        val raw = """
            {
              "data": [
                {"id": "mistral-embed"},
                {"id": "deepseek-v4-1-flash-1017"},
                {"id": "mistral-ocr-latest"},
                {"id": "mistral-large-latest"},
                {"id": "deepseek-v4-1-flash-1017"}
              ]
            }
        """.trimIndent()
        val parsed = VpsBootstrapEngine.parseModelIdsFromJson(raw)
        assertEquals(
            listOf("deepseek-v4-1-flash-1017", "mistral-large-latest", "mistral-embed", "mistral-ocr-latest"),
            parsed
        )
        assertTrue(VpsBootstrapEngine.PROVIDER_PRESETS.any { it.id == "mistral" && it.baseUrl == "https://api.mistral.ai/v1" })
        assertTrue(VpsBootstrapEngine.PROVIDER_PRESETS.any { it.id == "custom" && it.baseUrl.isEmpty() })
    }
}
