package com.skyfall.android.brain

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiStreamClientTest {

    @Test
    fun defaultThinkingConfigMatchesLatencyRules() {
        assertEquals(mapOf("thinkingBudget" to 0), GeminiSseClient.defaultThinkingConfig("gemini-2.5-flash"))
        assertEquals(mapOf("thinkingLevel" to "minimal"), GeminiSseClient.defaultThinkingConfig("gemini-3.1-flash-lite"))
        assertEquals(mapOf("thinkingLevel" to "low"), GeminiSseClient.defaultThinkingConfig("gemini-3.8-flash"))
        assertEquals(mapOf("thinkingLevel" to "low"), GeminiSseClient.defaultThinkingConfig("gemini-4-flash"))
        assertNull(GeminiSseClient.defaultThinkingConfig("gemini-4-live"))
        assertNull(GeminiSseClient.defaultThinkingConfig("gemini-2.5-pro"))
    }

    @Test
    fun streamsLinesFiltersThoughtsAndParsesUsage() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val sseBody = buildString {
                append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"internal reasoning\",\"thought\":true},{\"text\":\"tap #1\\nscroll \"}]}}]}\n\n")
                append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"down\\ndone \\\"Done\\\"\"}]}}],\"usageMetadata\":{\"promptTokenCount\":120,\"candidatesTokenCount\":15}}\n\n")
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody),
            )

            val client = GeminiSseClient(
                httpClient = OkHttpClient(),
                apiKey = "test-key",
                model = "gemini-2.5-flash",
                baseUrl = server.url("/v1beta").toString().trimEnd('/'),
            )
            val lines = mutableListOf<String>()
            val usage = client.streamTurn(
                systemPrompt = "sys",
                messages = listOf(TurnMessage("user", "hi")),
                imageJpegBase64 = null,
                onLine = { lines += it },
            )

            assertEquals(listOf("tap #1", "scroll down", "done \"Done\""), lines)
            assertEquals(120L, usage.inputTokens)
            assertEquals(15L, usage.outputTokens)
            val recorded = server.takeRequest()
            assertEquals("test-key", recorded.getHeader("x-goog-api-key"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun retriesWithoutThinkingConfigOnHttp400() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(400).setBody("{\"error\":{\"message\":\"thinkingConfig unsupported\"}}"))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"back\\ndone \\\"OK\\\"\"}]}}]}\n\n"),
            )

            val client = GeminiSseClient(
                httpClient = OkHttpClient(),
                apiKey = "test-key",
                model = "gemini-2.5-flash",
                baseUrl = server.url("/v1beta").toString().trimEnd('/'),
            )
            val lines = mutableListOf<String>()
            client.streamTurn("sys", listOf(TurnMessage("user", "go back")), null) { lines += it }

            assertEquals(listOf("back", "done \"OK\""), lines)
            assertEquals(2, server.requestCount)
            val firstBody = server.takeRequest().body.readUtf8()
            val secondBody = server.takeRequest().body.readUtf8()
            assertTrue(firstBody.contains("thinkingConfig"))
            assertTrue(!secondBody.contains("thinkingConfig"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun openAiCompatStreamsLinesAndParsesUsage() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val sseBody = buildString {
                append("data: {\"choices\":[{\"delta\":{\"content\":\"open_app \\\"Gmail\\\"\\n\"}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"content\":\"done \\\"Opened\\\"\"}}],\"usage\":{\"prompt_tokens\":88,\"completion_tokens\":9}}\n\n")
                append("data: [DONE]\n\n")
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody),
            )

            val client = OpenAiCompatSseClient(
                httpClient = OkHttpClient(),
                apiKey = "oa-key",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "gpt-4o-mini",
            )
            val lines = mutableListOf<String>()
            val usage = client.streamTurn("sys", listOf(TurnMessage("user", "open gmail")), null) { lines += it }

            assertEquals(listOf("open_app \"Gmail\"", "done \"Opened\""), lines)
            assertEquals(88L, usage.inputTokens)
            assertEquals(9L, usage.outputTokens)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun retriesAndFailsOverOnHttp503() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(503).setBody("{\"error\":{\"code\":503,\"message\":\"This model is currently experiencing high demand.\"}}"))
            server.enqueue(MockResponse().setResponseCode(503).setBody("{\"error\":{\"code\":503,\"message\":\"Still overloaded\"}}"))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"tap #2\\ndone \\\"Recovered\\\"\"}]}}]}\n\n"),
            )

            val client = GeminiSseClient(
                httpClient = OkHttpClient(),
                apiKey = "test-key",
                model = "gemini-2.5-flash",
                baseUrl = server.url("/v1beta").toString().trimEnd('/'),
                retryDelayMs = 0L,
            )
            val lines = mutableListOf<String>()
            client.streamTurn("sys", listOf(TurnMessage("user", "tap button")), null) { lines += it }

            assertEquals(listOf("tap #2", "done \"Recovered\""), lines)
            assertEquals(3, server.requestCount)
            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            val req3 = server.takeRequest()
            assertTrue(req1.path!!.contains("gemini-2.5-flash:"))
            assertTrue(req2.path!!.contains("gemini-2.5-flash:"))
            assertTrue(req3.path!!.contains("gemini-2.5-flash-lite:"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun attachesInlineWavAudioPartWhenProvided() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"heard \\\"Open Gmail\\\"\\nopen_app \\\"Gmail\\\"\\ndone \\\"Opened Gmail\\\"\"}]}}]}\n\n"),
            )

            val client = GeminiSseClient(
                httpClient = OkHttpClient(),
                apiKey = "test-key",
                model = "gemini-2.5-flash",
                baseUrl = server.url("/v1beta").toString().trimEnd('/'),
            )
            val lines = mutableListOf<String>()
            client.streamTurn(
                systemPrompt = "sys",
                messages = listOf(TurnMessage("user", "listen to audio")),
                imageJpegBase64 = null,
                audioWavBase64 = "UklGRg==",
            ) { lines += it }

            assertEquals(3, lines.size)
            val body = server.takeRequest().body.readUtf8()
            assertTrue(body.contains("\"mime_type\":\"audio/wav\""))
            assertTrue(body.contains("\"data\":\"UklGRg==\""))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun openAiCompatFallsBackToTextOnlyOnImageHttp400() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody("{\"error\":{\"message\":\"image_url not supported by text-only model\"}}"),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"tap #2\\ndone \\\"OK\\\"\"}}]}\n\n"),
            )

            val client = OpenAiCompatSseClient(
                httpClient = OkHttpClient(),
                apiKey = "sk-runa-test",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "deepseek-v4.1-flash",
                retryDelayMs = 0L,
            )
            val lines = mutableListOf<String>()
            client.streamTurn("sys", listOf(TurnMessage("user", "tap ok")), "abc123") { lines += it }

            assertEquals(listOf("tap #2", "done \"OK\""), lines)
            assertEquals(2, server.requestCount)
            val req1Body = server.takeRequest().body.readUtf8()
            val req2Body = server.takeRequest().body.readUtf8()
            assertTrue(req1Body.contains("\"reasoning_effort\":\"none\""))
            assertTrue(req1Body.contains("\"image_url\""))
            assertTrue(!req2Body.contains("\"image_url\""))
        } finally {
            server.shutdown()
        }
    }
}
