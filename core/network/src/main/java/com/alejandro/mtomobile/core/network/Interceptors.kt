package com.alejandro.mtomobile.core.network

import com.alejandro.mtomobile.core.auth.AccessToken
import com.alejandro.mtomobile.core.auth.SessionManager
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.UUID
import javax.inject.Inject

const val CORRELATION_HEADER = "X-Correlation-Id"

/** Cada llamada lleva un `X-Correlation-Id` nuevo: es la referencia de los avisos de error. */
class CorrelationIdInterceptor @Inject constructor() : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(chain.request().newBuilder().header(CORRELATION_HEADER, UUID.randomUUID().toString()).build())
}

/**
 * Pone el Bearer y, ante un 401, renueva el token y repite **una vez**.
 *
 * `runBlocking` aquí es deliberado: un interceptor de OkHttp es síncrono y corre en un hilo del pool de
 * OkHttp, nunca en el principal, y la renovación va en un solo vuelo dentro de [SessionManager].
 */
class BearerInterceptor @Inject constructor(private val sessions: SessionManager) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val token = tokenOrThrow(rejected = null)
        val response = chain.proceed(chain.request().withBearer(token))
        if (response.code != 401) return response

        response.close()
        val renewed = tokenOrThrow(rejected = token)
        return chain.proceed(chain.request().withBearer(renewed))
    }

    private fun tokenOrThrow(rejected: String?): String =
        when (val result = runBlocking { sessions.accessToken(rejected) }) {
            is AccessToken.Available -> result.value
            // Keycloak mudo: la llamada a la API ni salió.
            is AccessToken.Unreachable -> throw ApiException.Unreachable(reference = null, cause = result.cause)
            AccessToken.SignedOut -> throw ApiException.SessionExpired()
        }

    private fun okhttp3.Request.withBearer(token: String) = newBuilder().header("Authorization", "Bearer $token").build()
}

/**
 * El más externo de la cadena: convierte cada respuesta de error y cada fallo de transporte en su
 * [ApiException], con la referencia que se mandó.
 */
class ApiErrorInterceptor @Inject constructor() : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = try {
            chain.proceed(chain.request())
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            // La petición ya lleva su id si el fallo fue después del interceptor de correlación; aquí no se ve.
            throw if (neverLeft(e)) ApiException.Unreachable(null, e) else ApiException.Unanswered(null, e)
        }
        if (response.isSuccessful) return response

        val correlationId = response.header(CORRELATION_HEADER) ?: response.request.header(CORRELATION_HEADER)
        val problem = response.use {
            ApiProblem.parse(
                status = it.code,
                body = runCatching { it.peekBody(MAX_ERROR_BODY).string() }.getOrNull(),
                contentType = it.header("Content-Type"),
                correlationId = correlationId,
                retryAfter = it.header("Retry-After"),
            )
        }
        throw when (response.code) {
            400, 422 -> ApiException.Validation(problem)
            401 -> ApiException.SessionExpired()
            403 -> ApiException.Forbidden(problem)
            404 -> ApiException.NotFound(problem)
            409 -> ApiException.Conflict(problem)
            429 -> ApiException.TooManyRequests(problem)
            502, 503 -> ApiException.Unavailable(problem)
            // Un 504 no es un 503: salió y el servicio no contestó a tiempo.
            504 -> ApiException.Unanswered(problem.reference, null)
            else -> ApiException.Other(problem)
        }
    }

    /** Solo lo que seguro no viajó; lo ambiguo (cualquier plazo, una conexión cortada) cae del lado de «no se sabe». */
    private fun neverLeft(e: IOException): Boolean = generateSequence<Throwable>(e) { it.cause }.any {
        it is ConnectException || it is UnknownHostException || it is NoRouteToHostException
    }

    private companion object {
        const val MAX_ERROR_BODY = 64 * 1024L
    }
}
