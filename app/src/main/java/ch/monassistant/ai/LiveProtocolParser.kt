package ch.monassistant.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

data class LiveFunctionCall(
    val id: String,
    val name: String,
    val args: JsonObject
)

data class LiveFunctionResponsePayload(
    val id: String,
    val name: String,
    val response: JsonObject
)

sealed interface LiveServerEvent {
    data object SetupComplete : LiveServerEvent
    data class AudioChunk(val pcmBytes: ByteArray, val mimeType: String) : LiveServerEvent
    data class InputTranscript(val text: String) : LiveServerEvent
    data class OutputTranscript(val text: String) : LiveServerEvent
    data class ModelText(val text: String) : LiveServerEvent
    data class WebSearchQueries(val queries: List<String>) : LiveServerEvent
    data object Interrupted : LiveServerEvent
    data object TurnComplete : LiveServerEvent
    data class ToolCall(val calls: List<LiveFunctionCall>) : LiveServerEvent
    data class ToolCallCancellation(val ids: List<String>) : LiveServerEvent
    data class SessionResumption(val handle: String) : LiveServerEvent
    data class GoAway(val timeLeft: String?) : LiveServerEvent
    data class ServerError(val message: String) : LiveServerEvent
}

/**
 * Pure Kotlin serializer & parser for Gemini Live API (BidiGenerateContent v1beta).
 */
object LiveProtocolParser {

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun normalizeLiveModelName(model: String): String {
        val trimmed = model.trim()
        return if (trimmed.startsWith("models/")) trimmed else "models/$trimmed"
    }

    fun buildSetupMessage(
        model: String,
        voiceName: String,
        systemInstruction: String,
        withConversationTuning: Boolean = true,
        resumptionHandle: String? = null
    ): String {
        val payload = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", normalizeLiveModelName(model))
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray {
                        add(JsonPrimitive("AUDIO"))
                    })
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject {
                            put("prebuiltVoiceConfig", buildJsonObject {
                                put("voiceName", voiceName.ifBlank { "Aoede" })
                            })
                        })
                    })
                })
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put("text", systemInstruction)
                        })
                    })
                })
                put("inputAudioTranscription", buildJsonObject {})
                put("outputAudioTranscription", buildJsonObject {})
                put("tools", buildLiveToolsJsonArray())
                if (withConversationTuning) {
                    // Il cherche ses mots : on attend un vrai silence avant de lui répondre.
                    put("realtimeInputConfig", buildJsonObject {
                        put("automaticActivityDetection", buildJsonObject {
                            put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                            put("silenceDurationMs", END_OF_SPEECH_SILENCE_MS)
                        })
                    })
                    put("contextWindowCompression", buildJsonObject {
                        put("slidingWindow", buildJsonObject {})
                    })
                    put("sessionResumption", buildJsonObject {
                        if (!resumptionHandle.isNullOrBlank()) put("handle", resumptionHandle)
                    })
                }
            })
        }
        return payload.toString()
    }

    /** À envoyer quand le micro se met en pause : la conversation reste ouverte sans flux audio. */
    fun buildAudioStreamEnd(): String {
        return buildJsonObject {
            put("realtimeInput", buildJsonObject { put("audioStreamEnd", true) })
        }.toString()
    }

    fun buildLiveToolsJsonArray(): JsonArray {
        return buildJsonArray {
            add(buildJsonObject {
                put("googleSearch", buildJsonObject {})
            })
            add(buildJsonObject {
                put("functionDeclarations", buildFunctionDeclarations())
            })
        }
    }

    fun buildFunctionDeclarations(): JsonArray {
        return buildJsonArray {
            add(buildJsonObject {
                put("name", TOOL_PROPOSE_DRAFT)
                put(
                    "description",
                    "Propose le brouillon final à afficher en très gros caractères et à relire à voix haute avant que l'utilisateur appuie sur Coller."
                )
                put("parameters", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        put("subject", buildJsonObject {
                            put("type", "STRING")
                            put(
                                "description",
                                "Objet court et professionnel du mail, UNIQUEMENT si hasEmptySubjectField est vrai."
                            )
                        })
                        put("body", buildJsonObject {
                            put("type", "STRING")
                            put("description", "Corps complet du message final prêt à coller, sans faute.")
                        })
                        put("language", buildJsonObject {
                            put("type", "STRING")
                            put("description", "Code langue du message : 'fr' ou 'pt'.")
                        })
                        put("spoken_summary", buildJsonObject {
                            put("type", "STRING")
                            put("description", "Courte phrase orale chaleureuse résumant le brouillon proposé.")
                        })
                    })
                    put("required", buildJsonArray {
                        add(JsonPrimitive("body"))
                        add(JsonPrimitive("language"))
                    })
                })
            })
            add(buildJsonObject {
                put("name", TOOL_FINISH_DRAFT)
                put(
                    "description",
                    "À appeler UNIQUEMENT quand l'utilisateur vient de dire, après la lecture du brouillon, que le message lui convient. Le téléphone colle alors le texte ; il n'est jamais envoyé."
                )
            })
            add(buildJsonObject {
                put("name", TOOL_SAVE_PROFILE)
                put(
                    "description",
                    "Enregistre les informations personnelles que l'utilisateur vient de donner sur lui-même. Ne remplis que ce qu'il a dit."
                )
                put("parameters", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        listOf(
                            "first_name" to "Son prénom.",
                            "signature" to "Sa signature d'e-mail, telle qu'elle doit être écrite.",
                            "phone" to "Son numéro de téléphone.",
                            "address" to "Son adresse postale complète."
                        ).forEach { (field, fieldDescription) ->
                            put(field, buildJsonObject {
                                put("type", "STRING")
                                put("description", fieldDescription)
                            })
                        }
                    })
                })
            })
            add(buildJsonObject {
                put("name", TOOL_SEARCH_CONTACTS)
                put(
                    "description",
                    "Recherche locale dans les contacts du téléphone (prénom, nom, entreprise, numéro ou email)."
                )
                put("parameters", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        put("query", buildJsonObject {
                            put("type", "STRING")
                            put("description", "Nom, prénom ou entreprise à rechercher.")
                        })
                    })
                    put("required", buildJsonArray {
                        add(JsonPrimitive("query"))
                    })
                })
            })
            add(buildJsonObject {
                put("name", TOOL_SAVE_MEMORY)
                put(
                    "description",
                    "Enregistre localement une adresse, un nom d'immeuble/chantier, un contact ou une habitude vérifiée pour les futurs messages."
                )
                put("parameters", buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", buildJsonObject {
                        put("category", buildJsonObject {
                            put("type", "STRING")
                            put("description", "Une valeur parmi : ADDRESS, BUILDING, CONTACT, HABIT, OTHER.")
                        })
                        put("label", buildJsonObject {
                            put("type", "STRING")
                            put("description", "Intitulé court (ex. Immeuble Henry-Moussard).")
                        })
                        put("value", buildJsonObject {
                            put("type", "STRING")
                            put("description", "Information vérifiée complète (adresse, email, précision).")
                        })
                    })
                    put("required", buildJsonArray {
                        add(JsonPrimitive("category"))
                        add(JsonPrimitive("label"))
                        add(JsonPrimitive("value"))
                    })
                })
            })
        }
    }

    fun buildFunctionDeclarationsOnlyToolsJsonArray(): JsonArray {
        val allTools = buildLiveToolsJsonArray()
        return buildJsonArray {
            allTools.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                if (obj.containsKey("functionDeclarations")) {
                    add(obj)
                }
            }
        }
    }

    fun buildRealtimeAudioInput(pcm16kBytes: ByteArray): String {
        val base64Audio = Base64.getEncoder().encodeToString(pcm16kBytes)
        val payload = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", base64Audio)
                })
            })
        }
        return payload.toString()
    }

    fun buildClientTextTurn(text: String, turnComplete: Boolean = true): String {
        val payload = buildJsonObject {
            put("clientContent", buildJsonObject {
                put("turns", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject {
                                put("text", text)
                            })
                        })
                    })
                })
                put("turnComplete", turnComplete)
            })
        }
        return payload.toString()
    }

    fun buildToolResponse(responses: List<LiveFunctionResponsePayload>): String {
        val payload = buildJsonObject {
            put("toolResponse", buildJsonObject {
                put("functionResponses", buildJsonArray {
                    responses.forEach { item ->
                        add(buildJsonObject {
                            if (item.id.isNotBlank()) {
                                put("id", item.id)
                            }
                            put("name", item.name)
                            put("response", item.response)
                        })
                    }
                })
            })
        }
        return payload.toString()
    }

    fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()

        val events = mutableListOf<LiveServerEvent>()

        if (root.containsKey("setupComplete")) {
            events += LiveServerEvent.SetupComplete
        }

        root["error"]?.asObjectOrNull()?.let { errObj ->
            val msg = errObj["message"]?.asStringOrNull().orEmpty().ifBlank {
                "Erreur du serveur Gemini."
            }
            events += LiveServerEvent.ServerError(msg)
        }

        root["serverContent"]?.asObjectOrNull()?.let { sc ->
            if (sc["interrupted"]?.asBooleanOrNull() == true) {
                events += LiveServerEvent.Interrupted
            }

            sc["inputTranscription"]?.asObjectOrNull()?.get("text")?.asStringOrNull()?.let { txt ->
                if (txt.isNotEmpty()) {
                    events += LiveServerEvent.InputTranscript(txt)
                }
            }

            sc["outputTranscription"]?.asObjectOrNull()?.get("text")?.asStringOrNull()?.let { txt ->
                if (txt.isNotEmpty()) {
                    events += LiveServerEvent.OutputTranscript(txt)
                }
            }

            sc["groundingMetadata"]?.asObjectOrNull()?.get("webSearchQueries")?.asArrayOrNull()?.let { arr ->
                val queries = arr.mapNotNull { it.asStringOrNull()?.takeIf(String::isNotBlank) }
                if (queries.isNotEmpty()) {
                    events += LiveServerEvent.WebSearchQueries(queries)
                }
            }

            sc["modelTurn"]?.asObjectOrNull()?.get("parts")?.asArrayOrNull()?.forEach { partEl ->
                val part = partEl.asObjectOrNull() ?: return@forEach
                val isThought = part["thought"]?.asBooleanOrNull() == true
                part["inlineData"]?.asObjectOrNull()?.let { inline ->
                    val mime = inline["mimeType"]?.asStringOrNull() ?: "audio/pcm;rate=24000"
                    val data = inline["data"]?.asStringOrNull()
                    if (!data.isNullOrBlank()) {
                        val decoded = runCatching { Base64.getDecoder().decode(data) }.getOrNull()
                        if (decoded != null && decoded.isNotEmpty()) {
                            events += LiveServerEvent.AudioChunk(decoded, mime)
                        }
                    }
                }
                if (!isThought) {
                    part["text"]?.asStringOrNull()?.let { txt ->
                        if (txt.isNotBlank()) {
                            events += LiveServerEvent.ModelText(txt)
                        }
                    }
                }
            }

            if (sc["turnComplete"]?.asBooleanOrNull() == true) {
                events += LiveServerEvent.TurnComplete
            }
        }

        root["toolCall"]?.asObjectOrNull()?.get("functionCalls")?.asArrayOrNull()?.let { callsArray ->
            val calls = callsArray.mapNotNull { el ->
                val callObj = el.asObjectOrNull() ?: return@mapNotNull null
                val name = callObj["name"]?.asStringOrNull() ?: return@mapNotNull null
                val id = callObj["id"]?.asStringOrNull().orEmpty()
                val args = callObj["args"]?.asObjectOrNull() ?: buildJsonObject {}
                LiveFunctionCall(id = id, name = name, args = args)
            }
            if (calls.isNotEmpty()) {
                events += LiveServerEvent.ToolCall(calls)
            }
        }

        root["toolCallCancellation"]?.asObjectOrNull()?.get("ids")?.asArrayOrNull()?.let { idsArr ->
            val ids = idsArr.mapNotNull { it.asStringOrNull() }
            if (ids.isNotEmpty()) {
                events += LiveServerEvent.ToolCallCancellation(ids)
            }
        }

        root["sessionResumptionUpdate"]?.asObjectOrNull()?.let { update ->
            val handle = update["newHandle"]?.asStringOrNull()
            if (!handle.isNullOrBlank() && update["resumable"]?.asBooleanOrNull() != false) {
                events += LiveServerEvent.SessionResumption(handle)
            }
        }

        root["goAway"]?.asObjectOrNull()?.let { goAwayObj ->
            events += LiveServerEvent.GoAway(goAwayObj["timeLeft"]?.asStringOrNull())
        }

        return events
    }

    private fun JsonElement.asObjectOrNull(): JsonObject? = this as? JsonObject
    private fun JsonElement.asArrayOrNull(): JsonArray? = this as? JsonArray
    private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement.asBooleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

    const val TOOL_PROPOSE_DRAFT = "propose_draft"
    const val TOOL_FINISH_DRAFT = "finish_draft"
    const val TOOL_SAVE_PROFILE = "save_profile"
    const val END_OF_SPEECH_SILENCE_MS = 1_200
    const val TOOL_SEARCH_CONTACTS = "search_contacts"
    const val TOOL_SAVE_MEMORY = "save_memory"
}
