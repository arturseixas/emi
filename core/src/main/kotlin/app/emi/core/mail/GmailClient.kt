package app.emi.core.mail

import app.emi.websearch.EgressListener
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.util.Date
import java.util.Properties
import javax.mail.Address
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Transport
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility
import javax.mail.search.AndTerm
import javax.mail.search.BodyTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.ReceivedDateTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm

data class MailConfig(
    val address: String,
    val appPassword: String,
    val imapHost: String = "imap.gmail.com",
    val imapPort: Int = 993,
    val smtpHost: String = "smtp.gmail.com",
    val smtpPort: Int = 465,
    /** TLS implícito (padrão do Gmail). Só os testes usam false, contra servidor local. */
    val ssl: Boolean = true,
) {
    override fun toString() = "MailConfig(address=$address, imap=$imapHost:$imapPort, smtp=$smtpHost:$smtpPort)" // nunca imprime a senha
}

data class MailSummary(
    val uid: Long,
    val from: String,
    val fromAddress: String,
    val subject: String,
    val date: Long,
    val seen: Boolean,
    val snippet: String = "",
)

data class MailFull(
    val summary: MailSummary,
    val to: List<String>,
    val cc: List<String>,
    val body: String,
    val messageId: String?,
    val attachments: List<String>,
)

data class OutgoingMail(
    val to: List<String>,
    val cc: List<String> = emptyList(),
    val subject: String,
    val body: String,
    val inReplyTo: String? = null,
)

/**
 * Gmail por IMAP/SMTP com senha de app.
 *
 * Leitura NUNCA marca como lido: a pasta é aberta com EXAMINE (READ_ONLY) e o corpo é baixado
 * com BODY.PEEK (`mail.imap.peek=true`). Cada conexão fica registrada no log de rede.
 */
class GmailClient(private val config: MailConfig, private val egress: EgressListener) {

    private fun session(): Session {
        val p = Properties()
        val imapProto = if (config.ssl) "imaps" else "imap"
        p["mail.store.protocol"] = imapProto
        p["mail.$imapProto.host"] = config.imapHost
        p["mail.$imapProto.port"] = config.imapPort.toString()
        p["mail.$imapProto.peek"] = "true"
        p["mail.$imapProto.connectiontimeout"] = "15000"
        p["mail.$imapProto.timeout"] = "30000"
        p["mail.$imapProto.partialfetch"] = "false"
        if (config.ssl) {
            p["mail.imaps.ssl.checkserveridentity"] = "true"
            p["mail.smtps.ssl.checkserveridentity"] = "true"
        }
        val smtpProto = if (config.ssl) "smtps" else "smtp"
        p["mail.$smtpProto.host"] = config.smtpHost
        p["mail.$smtpProto.port"] = config.smtpPort.toString()
        p["mail.$smtpProto.auth"] = "true"
        p["mail.$smtpProto.connectiontimeout"] = "15000"
        p["mail.$smtpProto.timeout"] = "30000"
        return Session.getInstance(p)
    }

    private inline fun <T> withInbox(purpose: String, folderName: String = "INBOX", block: (IMAPFolder) -> T): T {
        val session = session()
        val store = session.getStore(if (config.ssl) "imaps" else "imap") as IMAPStore
        var ok = false
        try {
            store.connect(config.imapHost, config.imapPort, config.address, config.appPassword)
            val folder = store.getFolder(folderName) as IMAPFolder
            folder.open(Folder.READ_ONLY) // EXAMINE: o servidor não altera \Seen
            try {
                val r = block(folder)
                ok = true
                return r
            } finally {
                folder.close(false)
            }
        } finally {
            runCatching { store.close() }
            egress.onEgress(config.imapHost, "IMAP", purpose, 0, 0, if (ok) 200 else -1, "pasta $folderName, somente leitura")
        }
    }

    /** Testa usuário e senha (abre e fecha a caixa de entrada). */
    suspend fun verify(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching { withInbox("Testar login do Gmail") { it.messageCount } }
    }

    suspend fun recent(limit: Int = 20): List<MailSummary> = withContext(Dispatchers.IO) {
        withInbox("Listar emails recentes") { f ->
            val total = f.messageCount
            if (total == 0) return@withInbox emptyList()
            val msgs = f.getMessages(maxOf(1, total - limit + 1), total)
            summaries(f, msgs).sortedByDescending { it.date }
        }
    }

    suspend fun search(query: String?, days: Int?, limit: Int = 20): List<MailSummary> = withContext(Dispatchers.IO) {
        withInbox("Buscar emails") { f ->
            val terms = mutableListOf<SearchTerm>()
            val q = query?.trim().orEmpty()
            if (q.isNotEmpty()) terms += OrTerm(arrayOf(SubjectTerm(q), FromStringTerm(q), BodyTerm(q)))
            if (days != null && days > 0) terms += ReceivedDateTerm(ComparisonTerm.GE, Date(System.currentTimeMillis() - days * 86_400_000L))
            val msgs = when (terms.size) {
                0 -> f.messages.takeLast(limit).toTypedArray()
                1 -> f.search(terms[0])
                else -> f.search(AndTerm(terms.toTypedArray()))
            }
            summaries(f, msgs.takeLast(limit).toTypedArray()).sortedByDescending { it.date }
        }
    }

    suspend fun read(uid: Long): MailFull? = withContext(Dispatchers.IO) {
        withInbox("Ler email") { f ->
            val m = (f as UIDFolder).getMessageByUID(uid) as? MimeMessage ?: return@withInbox null
            val summary = summaries(f, arrayOf(m)).first()
            val attachments = mutableListOf<String>()
            val body = extractText(m, attachments).trim()
            MailFull(
                summary.copy(snippet = body.take(200)),
                to = m.getRecipients(Message.RecipientType.TO)?.map(::addr).orEmpty(),
                cc = m.getRecipients(Message.RecipientType.CC)?.map(::addr).orEmpty(),
                body = body,
                messageId = m.messageID,
                attachments = attachments,
            )
        }
    }

    /** Envia. Só é chamado pelo app depois do toque em "Enviar" e da confirmação. */
    suspend fun send(mail: OutgoingMail): Result<Unit> = withContext(Dispatchers.IO) {
        val bytes = (mail.subject.length + mail.body.length).toLong()
        val result = runCatching {
            val s = session()
            val msg = MimeMessage(s)
            msg.setFrom(InternetAddress(config.address))
            msg.setRecipients(Message.RecipientType.TO, mail.to.joinToString(","))
            if (mail.cc.isNotEmpty()) msg.setRecipients(Message.RecipientType.CC, mail.cc.joinToString(","))
            msg.setSubject(mail.subject, "UTF-8")
            msg.setText(mail.body, "UTF-8")
            if (mail.inReplyTo != null) {
                msg.setHeader("In-Reply-To", mail.inReplyTo)
                msg.setHeader("References", mail.inReplyTo)
            }
            msg.sentDate = Date()
            val transport = s.getTransport(if (config.ssl) "smtps" else "smtp")
            try {
                transport.connect(config.smtpHost, config.smtpPort, config.address, config.appPassword)
                transport.sendMessage(msg, msg.allRecipients)
            } finally {
                transport.close()
            }
        }
        egress.onEgress(config.smtpHost, "SMTP", "Enviar email confirmado", bytes, 0, if (result.isSuccess) 250 else -1, "para ${mail.to.joinToString()}")
        result
    }

    private fun summaries(f: IMAPFolder, msgs: Array<Message>): List<MailSummary> {
        val fp = FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) }
        f.fetch(msgs, fp)
        return msgs.map { m ->
            val from = m.from?.firstOrNull()
            MailSummary(
                uid = f.getUID(m),
                from = (from as? InternetAddress)?.personal?.takeIf { it.isNotBlank() } ?: from?.toString().orEmpty(),
                fromAddress = (from as? InternetAddress)?.address.orEmpty(),
                subject = m.subject?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) }.orEmpty(),
                date = (m.receivedDate ?: m.sentDate)?.time ?: 0L,
                seen = m.isSet(javax.mail.Flags.Flag.SEEN),
            )
        }
    }

    private fun addr(a: Address) = (a as? InternetAddress)?.address ?: a.toString()

    companion object {
        /** Texto do email: prefere text/plain; se só houver HTML, converte para texto. */
        fun extractText(p: Part, attachments: MutableList<String> = mutableListOf()): String {
            if (Part.ATTACHMENT.equals(p.disposition, ignoreCase = true) || (p.fileName != null && !p.isMimeType("text/*"))) {
                p.fileName?.let { attachments += runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) }
                return ""
            }
            return when {
                p.isMimeType("text/plain") -> p.content.toString()
                p.isMimeType("text/html") -> Jsoup.parse(p.content.toString()).wholeText().replace(Regex("\\n{3,}"), "\n\n")
                p.isMimeType("multipart/alternative") -> {
                    val mp = p.content as Multipart
                    val parts = (0 until mp.count).map { mp.getBodyPart(it) }
                    val plain = parts.firstOrNull { it.isMimeType("text/plain") }
                    if (plain != null) extractText(plain, attachments) else parts.joinToString("\n") { extractText(it, attachments) }
                }
                p.isMimeType("multipart/*") -> {
                    val mp = p.content as Multipart
                    (0 until mp.count).joinToString("\n") { extractText(mp.getBodyPart(it), attachments) }.trim()
                }
                p.isMimeType("message/rfc822") -> extractText(p.content as Part, attachments)
                else -> ""
            }
        }
    }
}
