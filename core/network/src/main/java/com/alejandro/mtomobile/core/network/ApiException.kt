package com.alejandro.mtomobile.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

/** Un error por campo, tal como lo nombra el servicio. */
data class FieldError(val field: String?, val message: String)

/**
 * Lo que un servicio dice de un fallo, leído de cualquiera de sus formatos (el `problem+json` de
 * mto-configuration y mto-users, el JSON de mto-stock, mto-maintenance y mto-production, el del gateway):
 * los mismos alias que `ApiProblem` del backoffice y `api/errors.js` de la SPA.
 */
data class ApiProblem(
    val status: Int,
    /** El código del servicio (`PRG-001`, `RPT-001`, `SCP-403`, `CON-001`…): por él se decide qué decir. */
    val code: String? = null,
    val detail: String? = null,
    /** La referencia que se enseña: la del cuerpo y, si no, el `X-Correlation-Id` que se mandó. */
    val reference: String? = null,
    val fieldErrors: List<FieldError> = emptyList(),
    val retryAfterSeconds: Long? = null,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(status: Int, body: String?, contentType: String?, correlationId: String?, retryAfter: String?): ApiProblem {
            val base = ApiProblem(status = status, reference = correlationId, retryAfterSeconds = retryAfter?.toLongOrNull())
            // Un cuerpo HTML (la página de error de un proxy) no se enseña nunca.
            if (body.isNullOrBlank() || contentType?.contains("html", ignoreCase = true) == true || body.trimStart().startsWith("<")) return base
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return base
            val errors = (obj["errors"] ?: obj["validationErrors"]) as? JsonArray
            return base.copy(
                code = obj.text("code") ?: obj.text("errorCode"),
                detail = obj.text("detail") ?: obj.text("message"),
                reference = obj.text("traceId") ?: obj.text("correlationId") ?: correlationId,
                fieldErrors = errors.orEmpty().mapNotNull { item ->
                    (item as? JsonObject)?.let { FieldError(it.text("field"), it.text("message") ?: return@let null) }
                },
            )
        }

        private fun JsonObject.text(key: String): String? =
            runCatching { this[key]?.jsonPrimitive?.takeIf { it.isString }?.content }.getOrNull()
    }
}

/**
 * Los fallos de la API, tipados en esta capa y no en las pantallas. Heredan de [IOException] para poder
 * salir de un interceptor de OkHttp.
 */
sealed class ApiException(message: String?, cause: Throwable? = null) : IOException(message, cause) {

    /** El servicio contestó con un error. */
    sealed class Http(val problem: ApiProblem) : ApiException(problem.detail ?: "HTTP ${problem.status}")

    class Validation(problem: ApiProblem) : Http(problem)
    class Forbidden(problem: ApiProblem) : Http(problem)
    class NotFound(problem: ApiProblem) : Http(problem)
    class Conflict(problem: ApiProblem) : Http(problem)
    class TooManyRequests(problem: ApiProblem) : Http(problem)

    /** 502 o 503: la petición no llegó a hacerse. Se puede reintentar. */
    class Unavailable(problem: ApiProblem) : Http(problem)
    class Other(problem: ApiProblem) : Http(problem)

    /** No hay sesión, o Keycloak ha dicho que ya no vale: hay que volver a entrar. */
    class SessionExpired : ApiException("session-expired")

    /** La petición **no llegó a salir** (sin cobertura, nombre sin resolver, conexión rechazada). Reintentar es seguro. */
    class Unreachable(val reference: String?, cause: Throwable?) : ApiException("unreachable", cause)

    /**
     * La petición **salió y no hubo respuesta** (un plazo vencido, una conexión cortada, el 504 del gateway).
     * El servicio pudo hacerla: una escritura solo se repite con su clave de idempotencia.
     */
    class Unanswered(val reference: String?, cause: Throwable?) : ApiException("unanswered", cause)
}
