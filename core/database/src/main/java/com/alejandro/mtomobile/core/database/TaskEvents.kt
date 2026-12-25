package com.alejandro.mtomobile.core.database

/**
 * El puente entre la cola de mantenimiento y el canal en vivo del corte, que son de dos módulos que no se conocen.
 *
 * Una tarea se dice a `mto-maintenance` por **un solo camino**: su API (la cola de mantenimiento) o, mientras el
 * dispositivo está en el corte de ese turno, el canal de `mto-field`, que la pasa a mantenimiento y guarda quién
 * hizo qué y cuándo esa noche. Si aun así llegara por los dos, no se duplica: ni el dispositivo ni `mto-field`
 * repiten a ciegas, los dos leen la tarea ante un 409.
 */
data class TaskDefect(val severity: String, val description: String)

/** Lo que el canal sabe llevar de una tarea completada. Ni el material ni el texto de defectos caben: eso va por la API. */
data class TaskCompletion(val notes: String?, val workComplete: Boolean, val defects: List<TaskDefect>)

/**
 * Una tarea iniciada ([completion] vacío) o completada, tal como la apuntó la persona.
 * [origin] es la operación de mantenimiento tal cual, para devolverla si el canal no la lleva.
 */
data class TaskEventDraft(
    val operationId: Long,
    val shiftId: String,
    val orderId: String,
    val taskId: String,
    val occurredAt: Long,
    val origin: String,
    val completion: TaskCompletion? = null,
)

/** El canal en vivo, visto desde mantenimiento. */
fun interface TaskEventChannel {
    /** Se la queda el canal (`true`) solo si el dispositivo está dentro del corte de ese turno. Si no, va por la API. */
    suspend fun offer(draft: TaskEventDraft): Boolean
}

/** Lo que el canal le dice a mantenimiento de una tarea que se quedó. */
interface TaskEventOutcomes {
    /** `mto-field` la pasó a mantenimiento: lo pintado de memoria se puede sustituir por lo que guardó el servicio. */
    suspend fun applied(shiftId: String, orderId: String, taskId: String)

    /**
     * Vuelve a la cola de mantenimiento: con [reason], el servicio dijo que no (queda a la vista, como cualquier
     * rechazo); sin él, el canal se acabó sin haberla llevado, y sale por la API.
     */
    suspend fun returned(shiftId: String, orderId: String, taskId: String, origin: String, reason: String?)
}
