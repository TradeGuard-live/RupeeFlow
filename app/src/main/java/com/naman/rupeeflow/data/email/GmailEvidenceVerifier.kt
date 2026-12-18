package com.naman.rupeeflow.data.email

import com.google.api.services.gmail.model.MessagePartHeader
import java.util.Locale

/** Sender text alone is not proof of origin. Unauthenticated mail remains available for review. */
internal object GmailEvidenceVerifier {
    fun hasAlignedAuthentication(headers: List<MessagePartHeader>, from: String?): Boolean {
        val address = EmailTextExtractor.extractAddress(from) ?: return false
        val domain = address.substringAfterLast('@').lowercase(Locale.ROOT)
        if (!EmailTextExtractor.domainMatches(address, BankEmailSupportCatalog.ALL_TRUSTED_GMAIL_DOMAINS.toSet())) return false
        // Use the first receiver-added Authentication-Results header, never arbitrary body text.
        val result = headers.firstOrNull { it.name.equals("Authentication-Results", true) }?.value
            ?.lowercase(Locale.ROOT) ?: return false
        if (!result.trimStart().startsWith("mx.google.com;")) return false
        return result.split(';').any { clause ->
            Regex("(?:^|\\s)dmarc=pass(?=\\s|$)").containsMatchIn(clause) &&
                Regex("(?:^|\\s)header\\.from=([^\\s()]+)").find(clause)?.groupValues?.get(1) == domain
        }
    }
}
