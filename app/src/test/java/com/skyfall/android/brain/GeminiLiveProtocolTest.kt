package com.skyfall.android.brain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveProtocolTest {

    @Test
    fun buildsBidiWebSocketUrlAndSetupPayload() {
        assertEquals(
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            GeminiLiveProtocol.buildWsUrl(),
        )

        val setupJson = GeminiLiveProtocol.buildSetupJson(
            model = "gemini-4-live",
            systemPrompt = "Control Android carefully.",
            voiceName = "Kore",
        )
        val root = Json.parseToJsonElement(setupJson) as JsonObject
        val setup = root["setup"]!!.jsonObject
        assertEquals("models/gemini-4-live", setup["model"]!!.jsonPrimitive.content)
        val genCfg = setup["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", genCfg["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("MEDIA_RESOLUTION_LOW", genCfg["mediaResolution"]!!.jsonPrimitive.content)
        val voice = genCfg["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject
        assertEquals("Kore", voice["voiceName"]!!.jsonPrimitive.content)
        assertTrue("contextWindowCompression" in setup)
        val vad = setup["realtimeInputConfig"]!!.jsonObject["automaticActivityDetection"]!!.jsonObject
        assertEquals(200, vad["silenceDurationMs"]!!.jsonPrimitive.int)
        val decls = setup["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertTrue(decls.any { it.jsonObject["name"]!!.jsonPrimitive.content == "act" })
        assertTrue(decls.any { it.jsonObject["name"]!!.jsonPrimitive.content == "guide_highlight" })
        assertTrue(decls.all { it.jsonObject["behavior"]?.jsonPrimitive?.content == "NON_BLOCKING" })

        val blockingSetupJson = GeminiLiveProtocol.buildSetupJson(
            model = "gemini-2.0-flash-live-001",
            systemPrompt = "Control Android carefully.",
            nonBlockingTools = false,
        )
        val blockingDecls = (Json.parseToJsonElement(blockingSetupJson) as JsonObject)["setup"]!!
            .jsonObject["tools"]!!.jsonArray[0]
            .jsonObject["functionDeclarations"]!!.jsonArray
        assertTrue(blockingDecls.all { "behavior" !in it.jsonObject })
        assertFalse(decls.isEmpty())
    }

    @Test
    fun buildsAudioVideoAndToolResponsePayloads() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val audioObj = Json.parseToJsonElement(GeminiLiveProtocol.buildAudioChunkJson(pcm)) as JsonObject
        val audio = audioObj["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
        assertEquals("AQIDBA==", audio["data"]!!.jsonPrimitive.content)

        val videoObj = Json.parseToJsonElement(GeminiLiveProtocol.buildVideoFrameJson("abc123")) as JsonObject
        val video = videoObj["realtimeInput"]!!.jsonObject["video"]!!.jsonObject
        assertEquals("image/jpeg", video["mimeType"]!!.jsonPrimitive.content)
        assertEquals("abc123", video["data"]!!.jsonPrimitive.content)

        val respObj = Json.parseToJsonElement(
            GeminiLiveProtocol.buildToolResponseJson("c1", "act", true, "Tapped", "[1] Button \"OK\"")
        ) as JsonObject
        val fr = respObj["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("c1", fr["id"]!!.jsonPrimitive.content)
        assertEquals("act", fr["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun parsesSetupToolCallTranscriptInterruptedAndUsage() {
        assertEquals(
            listOf(LiveServerEvent.SetupComplete),
            GeminiLiveProtocol.parseServerMessage("""{"setupComplete":{}}"""),
        )

        val toolMsg = """
            {"toolCall":{"functionCalls":[{"id":"call-1","name":"act","args":{"commands":"tap #3\nenter"}}]}}
        """.trimIndent()
        val toolEvents = GeminiLiveProtocol.parseServerMessage(toolMsg)
        assertEquals(1, toolEvents.size)
        val tc = (toolEvents.first() as LiveServerEvent.ToolCalls).calls.first()
        assertEquals("call-1", tc.id)
        assertEquals("act", tc.name)
        assertEquals("tap #3\nenter", tc.args["commands"])

        val audioAndTx = """
            {
              "serverContent": {
                "inputTranscription": {"text": "open gmail"},
                "outputTranscription": {"text": "Opening Gmail"},
                "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AQID"}}]},
                "turnComplete": true
              }
            }
        """.trimIndent()
        val events = GeminiLiveProtocol.parseServerMessage(audioAndTx)
        assertTrue(events.any { it == LiveServerEvent.InputTranscript("open gmail") })
        assertTrue(events.any { it == LiveServerEvent.OutputTranscript("Opening Gmail") })
        val audioDelta = events.filterIsInstance<LiveServerEvent.AudioDelta>().first()
        assertArrayEquals(byteArrayOf(1, 2, 3), audioDelta.pcmBytes)
        assertTrue(events.any { it == LiveServerEvent.TurnComplete })

        val interrupted = GeminiLiveProtocol.parseServerMessage("""{"serverContent":{"interrupted":true}}""")
        assertEquals(listOf(LiveServerEvent.Interrupted), interrupted)

        val usage = GeminiLiveProtocol.parseServerMessage(
            """{"usageMetadata":{"promptTokensDetails":[{"modality":"AUDIO","tokenCount":100},{"modality":"IMAGE","tokenCount":258}],"responseTokensDetails":[{"modality":"AUDIO","tokenCount":40}]}}"""
        )
        assertEquals(
            listOf(LiveServerEvent.Usage(inAudio = 100, inImage = 258, inText = 0, outAudio = 40, outText = 0)),
            usage,
        )
    }
}
