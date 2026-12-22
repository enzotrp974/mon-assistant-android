package ch.monassistant.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LiveProtocolParserTest {

    @Test
    fun `buildSetupMessage produces valid BidiGenerateContent setup payload`() {
        val raw = LiveProtocolParser.buildSetupMessage(
            model = "gemini-live-1",
            voiceName = "Aoede",
            systemInstruction = "Tu aides Papa."
        )
        val root = Json.parseToJsonElement(raw).jsonObject
        val setup = root["setup"]!!.jsonObject

        assertEquals("models/gemini-live-1", setup["model"]!!.jsonPrimitive.content)

        val genConfig = setup["generationConfig"]!!.jsonObject
        assertEquals(
            listOf("AUDIO"),
            genConfig["responseModalities"]!!.jsonArray.map { it.jsonPrimitive.content }
        )
        val voiceName = genConfig["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!
            .jsonObject["voiceName"]!!.jsonPrimitive.content
        assertEquals("Aoede", voiceName)

        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))

        val sysText = setup["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("Tu aides Papa.", sysText)

        val tools = setup["tools"]!!.jsonArray
        assertTrue(tools.any { it.jsonObject.containsKey("googleSearch") })
        val declarations = tools.first { it.jsonObject.containsKey("functionDeclarations") }
            .jsonObject["functionDeclarations"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(
            listOf("propose_draft", "finish_draft", "save_profile", "search_contacts", "save_memory"),
            declarations
        )
    }

    @Test
    fun `buildRealtimeAudioInput encodes pcm16k chunk as base64`() {
        val pcm = byteArrayOf(1, 2, 3, 4, -5, -6)
        val raw = LiveProtocolParser.buildRealtimeAudioInput(pcm)
        val audio = Json.parseToJsonElement(raw).jsonObject["realtimeInput"]!!
            .jsonObject["audio"]!!.jsonObject

        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
        val decoded = Base64.getDecoder().decode(audio["data"]!!.jsonPrimitive.content)
        assertArrayEquals(pcm, decoded)
    }

    @Test
    fun `buildClientTextTurn and buildToolResponse produce expected JSON`() {
        val turnRaw = LiveProtocolParser.buildClientTextTurn("Bonjour")
        val clientContent = Json.parseToJsonElement(turnRaw).jsonObject["clientContent"]!!.jsonObject
        assertEquals("true", clientContent["turnComplete"]!!.jsonPrimitive.content)
        assertEquals(
            "Bonjour",
            clientContent["turns"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        )

        val toolRaw = LiveProtocolParser.buildToolResponse(
            listOf(
                LiveFunctionResponsePayload(
                    id = "call-42",
                    name = "search_contacts",
                    response = kotlinx.serialization.json.buildJsonObject {
                        put("count", kotlinx.serialization.json.JsonPrimitive(1))
                    }
                )
            )
        )
        val funcResp = Json.parseToJsonElement(toolRaw).jsonObject["toolResponse"]!!
            .jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("call-42", funcResp["id"]!!.jsonPrimitive.content)
        assertEquals("search_contacts", funcResp["name"]!!.jsonPrimitive.content)
        assertEquals("1", funcResp["response"]!!.jsonObject["count"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parseServerMessage handles setupComplete, audio, transcriptions, grounding, interruption, turnComplete, and toolCall`() {
        assertEquals(
            listOf(LiveServerEvent.SetupComplete),
            LiveProtocolParser.parseServerMessage("""{"setupComplete":{}}""")
        )

        val samplePcm = byteArrayOf(10, 20, 30, 40)
        val b64 = Base64.getEncoder().encodeToString(samplePcm)
        val serverMsg = """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": { "text": "Envoie à Marc" },
                "outputTranscription": { "text": "C'est noté." },
                "groundingMetadata": { "webSearchQueries": ["Immeuble Henry-Moussard Genève"] },
                "modelTurn": {
                  "parts": [
                    { "thought": true, "text": "thinking internal" },
                    { "inlineData": { "mimeType": "audio/pcm;rate=24000", "data": "$b64" } }
                  ]
                },
                "turnComplete": true
              }
            }
        """.trimIndent()

        val events = LiveProtocolParser.parseServerMessage(serverMsg)
        assertTrue(events.contains(LiveServerEvent.Interrupted))
        assertTrue(events.contains(LiveServerEvent.InputTranscript("Envoie à Marc")))
        assertTrue(events.contains(LiveServerEvent.OutputTranscript("C'est noté.")))
        assertTrue(events.contains(LiveServerEvent.WebSearchQueries(listOf("Immeuble Henry-Moussard Genève"))))
        assertTrue(events.contains(LiveServerEvent.TurnComplete))
        assertTrue(events.none { it is LiveServerEvent.ModelText })

        val audioChunk = events.filterIsInstance<LiveServerEvent.AudioChunk>().single()
        assertArrayEquals(samplePcm, audioChunk.pcmBytes)
        assertEquals("audio/pcm;rate=24000", audioChunk.mimeType)

        val toolCallJson = """
            {
              "toolCall": {
                "functionCalls": [
                  {
                    "id": "fc-1",
                    "name": "propose_draft",
                    "args": {
                      "subject": "Passage demain",
                      "body": "Bonjour,\n\nJe passe demain à l'Immeuble Henry-Moussard.\n\nCordialement,\nAntonio",
                      "language": "fr"
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val toolEvents = LiveProtocolParser.parseServerMessage(toolCallJson)
        val tc = toolEvents.filterIsInstance<LiveServerEvent.ToolCall>().single()
        assertEquals(1, tc.calls.size)
        assertEquals("fc-1", tc.calls[0].id)
        assertEquals("propose_draft", tc.calls[0].name)
        assertEquals("fr", tc.calls[0].args["language"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parseServerMessage handles malformed JSON gracefully`() {
        assertTrue(LiveProtocolParser.parseServerMessage("not-json").isEmpty())
    }

    @Test
    fun `patient setup can fall back to the minimal one and resume`() {
        val tuned = LiveProtocolParser.buildSetupMessage("gemini-live-1", "Kore", "x", resumptionHandle = "h1")
        assertTrue(tuned.contains("END_SENSITIVITY_LOW"))
        assertTrue(tuned.contains("\"handle\":\"h1\""))
        val minimal = LiveProtocolParser.buildSetupMessage("gemini-live-1", "Kore", "x", withConversationTuning = false)
        assertFalse(minimal.contains("realtimeInputConfig"))
        assertFalse(minimal.contains("sessionResumption"))
        val events = LiveProtocolParser.parseServerMessage(
            """{"sessionResumptionUpdate":{"newHandle":"h2","resumable":true}}"""
        )
        assertEquals(listOf(LiveServerEvent.SessionResumption("h2")), events)
    }
}
