package app.emi.mail

import app.emi.core.db.EgressLog
import app.emi.core.mail.GmailClient
import app.emi.core.mail.MailConfig
import app.emi.core.mail.MailFull
import app.emi.core.mail.MailSummary
import app.emi.core.mail.OutgoingMail
import app.emi.data.SecretStore
import app.emi.data.Settings
import java.util.concurrent.ConcurrentHashMap

/**
 * Gmail por IMAP/SMTP com senha de app. A senha só entra pela tela de Ajustes, fica cifrada
 * no Keystore e nunca passa pelo chat nem pelo modelo. Leitura sempre em modo somente leitura (PEEK).
 */
class MailService(private val settings: Settings, private val secrets: SecretStore, private val egress: EgressLog) {
    private val cache = ConcurrentHashMap<Long, MailSummary>()

    suspend fun configured(): Boolean = settings.current().mailAddress.isNotBlank() && secrets.has(SecretStore.GMAIL_APP_PASSWORD)

    suspend fun address(): String = settings.current().mailAddress

    private suspend fun client(): GmailClient {
        val address = settings.current().mailAddress
        val pass = secrets.get(SecretStore.GMAIL_APP_PASSWORD)
        require(address.isNotBlank() && pass != null) { "Email não configurado. Vá em Sistema › Email." }
        return GmailClient(MailConfig(address, pass), egress)
    }

    /** Testa o login antes de guardar. A senha vai cifrada para o Keystore. */
    suspend fun saveCredentials(address: String, appPassword: String): Result<Int> {
        val clean = appPassword.replace(" ", "")
        val test = GmailClient(MailConfig(address.trim(), clean), egress).verify()
        if (test.isSuccess) {
            settings.setMailAddress(address)
            secrets.put(SecretStore.GMAIL_APP_PASSWORD, clean)
        }
        return test
    }

    suspend fun forget() {
        secrets.remove(SecretStore.GMAIL_APP_PASSWORD)
        settings.setMailAddress("")
        cache.clear()
    }

    suspend fun recent(limit: Int = 25): List<MailSummary> = client().recent(limit).also { remember(it) }
    suspend fun search(query: String?, days: Int?, limit: Int = 20): List<MailSummary> = client().search(query, days, limit).also { remember(it) }
    suspend fun read(uid: Long): MailFull? = client().read(uid)

    /** Envio: só depois da confirmação explícita do usuário (diálogo na tela). */
    suspend fun sendConfirmed(mail: OutgoingMail): Result<Unit> = client().send(mail)

    fun cached(uid: Long): MailSummary? = cache[uid]

    private fun remember(list: List<MailSummary>) = list.forEach { cache[it.uid] = it }
}
