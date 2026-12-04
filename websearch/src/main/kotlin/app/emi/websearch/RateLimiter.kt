package app.emi.websearch

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Limita a frequência de requisições ao DuckDuckGo.
 *
 * - [minIntervalMillis]: espaço mínimo entre duas buscas (espera, sem falhar).
 * - [maxPerWindow] em [windowMillis]: teto de buscas; acima dele a busca é recusada
 *   com o tempo de espera, para nunca martelar o serviço.
 */
class RateLimiter(
    private val minIntervalMillis: Long = 4_000,
    private val maxPerWindow: Int = 30,
    private val windowMillis: Long = 60 * 60 * 1000L,
    private val maxWaitMillis: Long = 15_000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private val history = ArrayDeque<Long>()

    sealed interface Decision {
        data class Allowed(val waitedMillis: Long) : Decision
        data class Denied(val retryAfterMillis: Long) : Decision
    }

    suspend fun acquire(): Decision = mutex.withLock {
        val now = clock()
        while (history.isNotEmpty() && now - history.first() >= windowMillis) history.removeFirst()
        if (history.size >= maxPerWindow) {
            return Decision.Denied(windowMillis - (now - history.first()))
        }
        val last = history.lastOrNull()
        var waited = 0L
        if (last != null) {
            val wait = minIntervalMillis - (now - last)
            if (wait > 0) {
                if (wait > maxWaitMillis) return Decision.Denied(wait)
                sleeper(wait)
                waited = wait
            }
        }
        history.addLast(clock())
        Decision.Allowed(waited)
    }
}
