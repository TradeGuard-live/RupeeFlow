package com.naman.rupeeflow.data

import com.google.api.services.gmail.model.MessagePartHeader
import com.naman.rupeeflow.data.email.GmailEvidenceVerifier
import org.junit.Assert.*
import org.junit.Test

class GmailEvidenceVerifierTest {
    private fun verified(result: String) = GmailEvidenceVerifier.hasAlignedAuthentication(
        listOf(MessagePartHeader().setName("Authentication-Results").setValue(result)),
        "Bank <alerts@hdfcbank.com>")

    @Test fun alignedReceiverResultIsAccepted() {
        assertTrue(verified("mx.google.com; dmarc=pass (p=REJECT) header.from=hdfcbank.com"))
    }
    @Test fun malformedDomainTokensAreRejected() {
        for (domain in listOf("hdfcbank.com@evil.test", "hdfcbank.com/evil", "hdfcbank.com.evil", "hdfcbank.com,")) {
            assertFalse(domain, verified("mx.google.com; dmarc=pass header.from=$domain"))
        }
    }
    @Test fun malformedPassTokenAndUntrustedReceiverAreRejected() {
        assertFalse(verified("mx.google.com; dmarc=pass.invalid header.from=hdfcbank.com"))
        assertFalse(verified("evil.test; dmarc=pass header.from=hdfcbank.com"))
        assertFalse(verified("mx.google.com; dmarc=fail header.from=hdfcbank.com"))
    }
}
