package com.skyfall.android.brain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeminiTtsProtocolTest {

    @Test
    fun buildsRequestJsonWithAudioModalityAndPrebuiltVoice() {
        val reqJson = GeminiTtsProtocol.buildRequestJson("Opening Gmail", voiceName = "Kore")
        val obj = Json.parseToJsonElement(reqJson) as JsonObject
        val genCfg = obj["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", genCfg["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        val voice = genCfg["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject
        assertEquals("Kore", voice["voiceName"]!!.jsonPrimitive.content)
    }

    @Test
    fun parsesInlineAudioPcmBytesFromCandidateParts() {
        val responseJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {"inlineData": {"mimeType": "audio/L16;rate=24000", "data": "AQIDBA=="}}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val bytes = GeminiTtsProtocol.parseAudioPcm(responseJson)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), bytes)
        assertNull(GeminiTtsProtocol.parseAudioPcm("""{"candidates":[]}"""))
    }
}
