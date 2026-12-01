package nl.tippie.phpserver.core

/**
 * A failure presented to the user: what happened, what to try, and the raw
 * diagnostic details (log tail, exception) kept separate so the UI can show the
 * readable part first and the details on demand.
 */
data class ServerError(
    val title: String,
    val message: String,
    val suggestion: String? = null,
    val details: String? = null,
) {
    companion object {
        fun fromException(title: String, t: Throwable, suggestion: String? = null) = ServerError(
            title = title,
            message = t.message ?: t.javaClass.simpleName,
            suggestion = suggestion,
            details = t.stackTraceToString().lines().take(12).joinToString("\n"),
        )
    }
}

class ServerException(val error: ServerError) : Exception(error.message)
