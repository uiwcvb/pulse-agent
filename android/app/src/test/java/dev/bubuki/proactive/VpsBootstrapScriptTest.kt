package dev.bubuki.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VpsBootstrapScriptTest {
    @Test
    fun normalizeBaseUrlStripsEndpointSuffixes() {
        assertEquals("https://api.mistral.ai/v1", VpsBootstrapEngine.normalizeBaseUrl("https://api.mistral.ai/v1/chat/completions"))
        assertEquals("https://api.deepseek.com/v1", VpsBootstrapEngine.normalizeBaseUrl("  https://api.deepseek.com/v1/models/ "))
        assertEquals("https://example.com/v1", VpsBootstrapEngine.normalizeBaseUrl("https://example.com/v1/"))
    }

    @Test
    fun cleanSshHostParsesProtocolUserAndPort() {
        assertEquals("198.51.100.10" to 2222, VpsBootstrapEngine.cleanSshHost("ssh://ubuntu@198.51.100.10:2222"))
        assertEquals("198.51.100.10" to 2200, VpsBootstrapEngine.cleanSshHost("root@198.51.100.10:2200"))
        assertEquals("my.vps.example" to null, VpsBootstrapEngine.cleanSshHost("https://my.vps.example/foo"))
    }

    @Test
    fun parsePairCodeHandlesPrefixAndRawFormat() {
        assertEquals(
            "http://198.51.100.10:18190" to "abc123token",
            VpsBootstrapEngine.parsePairCode("DSCLAW1:http://198.51.100.10:18190/|abc123token")
        )
        assertNull(VpsBootstrapEngine.parsePairCode("not-a-valid-pair-code"))
    }

    @Test
    fun parseModelIdsOrdersChatModelsBeforeEmbeddingsAndDeduplicates() {
        val raw = """
            {"data":[
              {"id":"mistral-embed"},
              {"id":"deepseek-chat"},
              {"id":"voxtral-mini-transcribe"},
              {"id":"mistral-large-latest"},
              {"id":"deepseek-chat"}
            ]}
        """.trimIndent()
        val parsed = VpsBootstrapEngine.parseModelIdsFromJson(raw)
        assertEquals(
            listOf("deepseek-chat", "mistral-large-latest", "mistral-embed", "voxtral-mini-transcribe"),
            parsed
        )
    }

    @Test
    fun extractContentAndThoughtSeparatesStructuredThinkingBlocks() {
        val delta = org.json.JSONObject(
            """
            {
              "content": [
                {"type":"thinking","thinking":[{"type":"text","text":"Checking SSH host"}]},
                {"type":"text","text":"已连上服务器。"}
              ]
            }
            """.trimIndent()
        )
        val (content, thought) = extractContentAndThought(delta)
        assertEquals("已连上服务器。", content)
        assertEquals("Checking SSH host", thought)
    }
}
