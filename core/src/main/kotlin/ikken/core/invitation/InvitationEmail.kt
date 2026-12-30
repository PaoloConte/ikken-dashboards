package ikken.core.invitation

import ikken.core.mail.MailMessage
import ikken.shared.Language
import ikken.shared.Role

private const val INSTANCE_NAME = "Ikken"

/** The email of an invitation, in the invitation's [language]: plain text and the same as simple HTML. */
internal fun invitationEmail(language: Language, to: String, invitedBy: String, role: Role, link: String): MailMessage {
    val texts = when (language) {
        Language.EN -> Texts(
            subject = "$invitedBy invited you to $INSTANCE_NAME",
            intro = "$invitedBy invited you to $INSTANCE_NAME as ${roleName(language, role)}.",
            action = "Open this link to sign in:",
            expiry = "The link is valid for 48 hours and can be used once.",
        )
        Language.IT -> Texts(
            subject = "$invitedBy ti ha invitato su $INSTANCE_NAME",
            intro = "$invitedBy ti ha invitato su $INSTANCE_NAME come ${roleName(language, role)}.",
            action = "Apri questo link per accedere:",
            expiry = "Il link è valido per 48 ore e può essere usato una sola volta.",
        )
    }
    val text = "${texts.intro}\n\n${texts.action}\n$link\n\n${texts.expiry}\n"
    val html = "<!DOCTYPE html><html lang=\"${language.name.lowercase()}\"><body>" +
        "<p>${escapeHtml(texts.intro)}</p>" +
        "<p>${escapeHtml(texts.action)}<br><a href=\"${escapeHtml(link)}\">${escapeHtml(link)}</a></p>" +
        "<p>${escapeHtml(texts.expiry)}</p>" +
        "</body></html>"
    return MailMessage(to, texts.subject, text, html)
}

private class Texts(val subject: String, val intro: String, val action: String, val expiry: String)

/** The same words as the web app's. */
private fun roleName(language: Language, role: Role): String = when (language) {
    Language.EN -> when (role) {
        Role.ADMIN -> "administrator"
        Role.EDITOR -> "editor"
        Role.VIEWER -> "viewer"
    }
    Language.IT -> when (role) {
        Role.ADMIN -> "amministratore"
        Role.EDITOR -> "editor"
        Role.VIEWER -> "visualizzatore"
    }
}

internal fun escapeHtml(text: String): String = buildString(text.length) {
    for (char in text) {
        when (char) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(char)
        }
    }
}
