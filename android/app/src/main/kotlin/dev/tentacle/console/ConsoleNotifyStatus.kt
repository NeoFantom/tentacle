package dev.tentacle.console

import java.util.concurrent.CopyOnWriteArraySet

/** Process-local status of the background console reply WebSocket listener. */
internal object ConsoleNotifyStatus {
    enum class Mode { OFF, NEEDS_LOGIN, CONNECTING, CONNECTED, RECONNECTING }

    data class State(val mode: Mode = Mode.OFF)

    private val listeners = CopyOnWriteArraySet<(State) -> Unit>()

    @Volatile
    var value = State()
        private set

    fun publish(state: State) {
        if (value == state) return
        value = state
        listeners.forEach { it(state) }
    }

    fun observe(listener: (State) -> Unit): AutoCloseable {
        listeners.add(listener)
        listener(value)
        return AutoCloseable { listeners.remove(listener) }
    }
}
