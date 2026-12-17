package com.skyfall.android.brain

import com.skyfall.android.data.SkyfallSettings
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderModelFetcherTest {

    @Test
    fun fetchesModelsFromOpenAiCompatEndpoint() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"object":"list","data":[{"id":"kimi-k3"},{"id":"deepseek-v4.1-flash-fast"}]}"""),
            )

            val res = ProviderModelFetcher.fetchModels(
                httpClient = OkHttpClient(),
                providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "sk-test-key",
            )

            assertTrue(res.ok)
            assertEquals(listOf("deepseek-v4.1-flash-fast", "kimi-k3"), res.models)
            val req = server.takeRequest()
            assertEquals("/v1/models", req.path)
            assertEquals("Bearer sk-test-key", req.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchesModelsFromGeminiEndpointAndHandlesHttpErrors() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"models":[{"name":"models/gemini-2.5-flash"},{"name":"models/embedding-001"}]}"""),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .setBody("""{"error":{"message":"Invalid API key"}}"""),
            )

            val base = server.url("/v1beta").toString().trimEnd('/')
            val okRes = ProviderModelFetcher.fetchModels(
                httpClient = OkHttpClient(),
                providerType = SkyfallSettings.PROVIDER_GEMINI,
                baseUrl = "",
                apiKey = "AIza-test",
                geminiBaseUrl = base,
            )
            assertTrue(okRes.ok)
            assertEquals(listOf("gemini-2.5-flash"), okRes.models)
            val req = server.takeRequest()
            assertEquals("AIza-test", req.getHeader("x-goog-api-key"))

            val errRes = ProviderModelFetcher.fetchModels(
                httpClient = OkHttpClient(),
                providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
                baseUrl = base,
                apiKey = "bad",
            )
            assertFalse(errRes.ok)
            assertTrue(errRes.message.contains("401"))
            assertTrue(errRes.message.contains("Invalid API key"))
        } finally {
            server.shutdown()
        }
    }
}
