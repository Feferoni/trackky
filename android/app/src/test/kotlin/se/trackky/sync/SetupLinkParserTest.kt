package se.trackky.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class SetupLinkParserTest {
    private val token = "ab".repeat(32)
    private val ca = "0F".repeat(32)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun link(
        url: String = "https://192.168.1.50:8443",
        tokenValue: String? = token,
        caValue: String? = ca,
        v: String? = "1",
        extra: String = "",
    ): String {
        val parts =
            listOfNotNull(
                v?.let { "v=$it" },
                "url=${enc(url)}",
                tokenValue?.let { "token=$it" },
                caValue?.let { "ca=$it" },
            )
        return "trackky://setup?" + parts.joinToString("&") + extra
    }

    private fun problem(raw: String?) = (SetupLinkParser.parse(raw) as SetupLinkResult.Invalid).problem

    @Test
    fun aValidLink_isParsed_andNormalised() {
        val r = SetupLinkParser.parse(link(tokenValue = token.uppercase(), caValue = ca)) as SetupLinkResult.Valid
        assertEquals("192.168.1.50", r.link.host)
        assertEquals(8443, r.link.port)
        assertEquals("https://192.168.1.50:8443", r.link.address)
        assertEquals(token, r.link.token)
        assertEquals(ca.lowercase(), r.link.ca)
        assertEquals(ca.uppercase().chunked(2).joinToString(":"), r.link.caDisplay)
    }

    @Test
    fun theDefaultPortIsOmittedFromTheAddress() {
        val r = SetupLinkParser.parse(link(url = "https://pi.lan")) as SetupLinkResult.Valid
        assertEquals(443, r.link.port)
        assertEquals("https://pi.lan", r.link.address)
    }

    @Test
    fun toStringNeverShowsTheToken() {
        val r = SetupLinkParser.parse(link()) as SetupLinkResult.Valid
        assertFalse(r.link.toString().contains(token))
        assertFalse(r.toString().contains(token))
    }

    @Test
    fun unknownOrMissingVersion_isRejected() {
        assertEquals(SetupLinkProblem.UNKNOWN_VERSION, problem(link(v = "2")))
        assertEquals(SetupLinkProblem.UNKNOWN_VERSION, problem(link(v = "")))
        assertEquals(SetupLinkProblem.MISSING_FIELD, problem(link(v = null)))
    }

    @Test
    fun missingFields_areRejected() {
        assertEquals(SetupLinkProblem.MISSING_FIELD, problem(link(tokenValue = null)))
        assertEquals(SetupLinkProblem.MISSING_FIELD, problem(link(caValue = null)))
        assertEquals(SetupLinkProblem.MISSING_FIELD, problem("trackky://setup?v=1&token=$token&ca=$ca"))
    }

    @Test
    fun extraAndRepeatedFields_areRejected() {
        assertEquals(SetupLinkProblem.EXTRA_FIELD, problem(link(extra = "&x=1")))
        assertEquals(SetupLinkProblem.DUPLICATE_FIELD, problem(link(extra = "&token=$token")))
    }

    @Test
    fun badTokens_areRejected() {
        for (t in listOf("", "abc", "g".repeat(64), token + "a", token.dropLast(1))) {
            assertEquals(t, SetupLinkProblem.BAD_TOKEN, problem(link(tokenValue = t)))
        }
    }

    @Test
    fun badFingerprints_areRejected() {
        for (c in listOf("", "abc", "z".repeat(64), ca + "0", ca.chunked(2).joinToString(":"))) {
            assertEquals(c, SetupLinkProblem.BAD_CA, problem(link(caValue = c)))
        }
    }

    @Test
    fun urlsThatAreNotABareHttpsOrigin_areRejected() {
        assertEquals(SetupLinkProblem.NOT_HTTPS, problem(link(url = "ftp://192.168.1.50")))
        assertEquals(SetupLinkProblem.BAD_URL, problem(link(url = "https://192.168.1.50/path")))
        assertEquals(SetupLinkProblem.BAD_URL, problem(link(url = "https://u:p@192.168.1.50")))
        assertEquals(SetupLinkProblem.BAD_URL, problem(link(url = "https://192.168.1.50?x=1")))
        assertEquals(SetupLinkProblem.BAD_URL, problem(link(url = "not a url")))
        assertEquals(SetupLinkProblem.BAD_URL, problem(link(url = "")))
    }

    @Test
    fun plainHttp_isAcceptedOnlyForAPrivateAddressWithoutAFingerprint() {
        val ok = SetupLinkParser.parse(link(url = "http://192.168.1.50:8080", caValue = null)) as SetupLinkResult.Valid
        assertFalse(ok.link.isHttps)
        assertEquals(null, ok.link.ca)
        assertEquals(SetupLinkProblem.HTTP_WITH_CA, problem(link(url = "http://192.168.1.50")))
        assertEquals(SetupLinkProblem.HTTP_NOT_PRIVATE, problem(link(url = "http://8.8.8.8", caValue = null)))
        assertEquals(SetupLinkProblem.HTTP_NOT_PRIVATE, problem(link(url = "http://example.com", caValue = null)))
    }

    @Test
    fun otherSchemesHostsAndGarbage_areRejected() {
        assertEquals(SetupLinkProblem.NOT_A_SETUP_LINK, problem(null))
        assertEquals(SetupLinkProblem.NOT_A_SETUP_LINK, problem(""))
        assertEquals(SetupLinkProblem.NOT_A_SETUP_LINK, problem("https://setup?v=1"))
        assertEquals(SetupLinkProblem.NOT_A_SETUP_LINK, problem(link().replace("//setup", "//other")))
        assertEquals(SetupLinkProblem.NOT_A_SETUP_LINK, problem(link().replace("//setup", "//setup/extra")))
        assertEquals(SetupLinkProblem.NOT_A_SETUP_LINK, problem(link() + "#frag"))
        assertEquals(SetupLinkProblem.TOO_LONG, problem(link(extra = "&pad=" + "a".repeat(2000))))
    }

    @Test
    fun aRejectedLinkNeverEchoesTheToken() {
        val r = SetupLinkParser.parse(link(v = "9")) as SetupLinkResult.Invalid
        assertTrue(!r.toString().contains(token))
    }
}
