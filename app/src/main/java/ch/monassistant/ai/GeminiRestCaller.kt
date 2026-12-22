package ch.monassistant.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/** Réponse d'un service web ; [code] vaut 0 sans réseau et [TIMED_OUT] quand elle a trop tardé. */
internal data class WebReply(val code: Int, val body: String) {
    val isSuccess: Boolean get() = code in 200..299

    /** Modèle retiré, quota, surcharge ou silence : un autre modèle a ses chances. */
    val isWorthAnotherModel: Boolean get() = code == 0 || code == 404 || code == 429 || code >= 500

    companion object {
        const val TIMED_OUT = 504

        fun failed(cause: IOException) = WebReply(if (cause is InterruptedIOException) TIMED_OUT else 0, "")
    }
}

internal suspend fun OkHttpClient.postToGemini(url: String, apiKey: String, payload: JsonObject): WebReply {
    val request = Request.Builder()
        .url(url)
        .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header("x-goog-api-key", apiKey)
        .build()
    return fetch(request)
}

/** Un appel qu'on peut abandonner : la connexion se ferme avec la coroutine. */
internal suspend fun OkHttpClient.fetch(request: Request): WebReply = suspendCancellableCoroutine { continuation ->
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resume(WebReply.failed(e))

        override fun onResponse(call: Call, response: Response) {
            val reply = try {
                response.use { WebReply(it.code, it.body?.string().orEmpty()) }
            } catch (failure: IOException) {
                WebReply.failed(failure)
            }
            continuation.resume(reply)
        }
    })
}

/**
 * Le meilleur modèle d'abord ; s'il est saturé ou trop lent, le modèle léger part en parallèle et la
 * première bonne réponse gagne. Il n'attend jamais devant un écran figé.
 */
internal suspend fun firstGoodReply(
    backupAfterMs: Long,
    main: suspend () -> WebReply,
    backup: suspend () -> WebReply
): WebReply = withContext(Dispatchers.IO) {
    coroutineScope {
        val first = async { main() }
        val early = withTimeoutOrNull(backupAfterMs) { first.await() }
        if (early != null && !early.isWorthAnotherModel) return@coroutineScope early

        val second = async { backup() }
        if (early != null) return@coroutineScope second.await().takeIf { it.isSuccess } ?: early

        val (winner, other) = select {
            first.onAwait { it to second }
            second.onAwait { it to first }
        }
        if (winner.isSuccess) {
            other.cancel()
            winner
        } else {
            other.await().takeIf { it.isSuccess } ?: winner
        }
    }
}

/**
 * Une clé gratuite n'a pas droit à la recherche Google hors conversation : Google répond « quota » à chaque
 * fois. On le retient une heure pour ne pas perdre du temps à redemander.
 */
internal object SearchAllowance {
    private const val RETRY_AFTER_NANOS = 3_600_000_000_000L
    private val refusedAt = AtomicLong(0L)

    val isRefused: Boolean
        get() = refusedAt.get().let { it != 0L && System.nanoTime() - it < RETRY_AFTER_NANOS }

    fun markRefused() = refusedAt.set(System.nanoTime())

    fun reset() = refusedAt.set(0L)
}
