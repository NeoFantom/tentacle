package dev.tentacle.core

/** Read-only phone state exposed to the owner's console page. */
data class PhoneStatus(
    val device: String,
    val app: String,
    val lang: String,
    val running: Boolean,
    val paths: List<String>,
    val alerts: Int,
    val update: String?,
    val connectionError: Boolean = false,
) {
    fun toJson(): String = Json.stringify(linkedMapOf(
        "v" to 1,
        "device" to device,
        "app" to app,
        "lang" to lang,
        "running" to running,
        "paths" to paths,
        "alerts" to alerts,
        "update" to update,
        "attention" to attention(),
    ))

    /** New alerts first (fresh and actionable), then a stopped or unreachable phone, then an update. */
    private fun attention(): List<Map<String, Any>> = buildList {
        if (alerts > 0) add(linkedMapOf("kind" to "alerts", "count" to alerts))
        when {
            !running -> add(linkedMapOf("kind" to "stopped"))
            paths.isEmpty() || connectionError -> add(linkedMapOf("kind" to "offline"))
        }
        update?.let { add(linkedMapOf("kind" to "update", "version" to it)) }
    }
}
