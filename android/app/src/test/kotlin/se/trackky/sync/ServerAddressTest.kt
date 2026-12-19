package se.trackky.sync

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    private fun problem(
        text: String,
        plain: Boolean = false,
    ): AddressProblem? = (ServerAddress.parse(text, plain) as? AddressCheck.Invalid)?.problem

    @Test
    fun https_isAccepted_withHostnameIpAndPort() {
        for (text in listOf(
            "https://pi.example",
            "https://192.168.1.50",
            "https://192.168.1.50:8443",
            "https://[fd00::1]:8443",
            " https://pi.local ",
        )) {
            assertNull(text, problem(text))
        }
    }

    @Test
    fun emptyAndGarbage_areRejected() {
        assertEquals(AddressProblem.EMPTY, problem("  "))
        assertEquals(AddressProblem.NOT_A_URL, problem("192.168.1.50"))
        assertEquals(AddressProblem.NOT_A_URL, problem("https://"))
        assertEquals(AddressProblem.BAD_SCHEME, problem("ftp://192.168.1.50"))
        assertEquals(AddressProblem.BAD_SCHEME, problem("file:///etc/passwd"))
    }

    @Test
    fun pathQueryUserinfoFragment_areRejected() {
        for (text in listOf("https://pi/api", "https://pi/?a=b", "https://u:p@pi", "https://u@pi", "https://pi/#x")) {
            assertEquals(text, AddressProblem.EXTRA_PARTS, problem(text))
        }
    }

    @Test
    fun plainHttp_needsTheToggle() {
        assertEquals(AddressProblem.PLAIN_HTTP_OFF, problem("http://192.168.1.50", plain = false))
        assertNull(problem("http://192.168.1.50", plain = true))
    }

    @Test
    fun plainHttp_privateLoopbackLinkLocalAndLocalNames_areAllowed() {
        for (host in listOf(
            "10.0.0.1",
            "10.255.255.255",
            "172.16.0.1",
            "172.31.255.1",
            "192.168.0.10",
            "127.0.0.1",
            "169.254.1.1",
            "[::1]",
            "[fe80::1]",
            "[fd12:3456::1]",
            "[fc00::1]",
            "[::ffff:192.168.1.5]",
            "pi.local",
            "PI.LOCAL",
            "my.pi.local",
        )) {
            assertNull(host, problem("http://$host:8080", plain = true))
        }
    }

    @Test
    fun plainHttp_publicOrLookalikeHosts_areRejected() {
        for (host in listOf(
            "8.8.8.8",
            "172.15.0.1",
            "172.32.0.1",
            "192.169.0.1",
            "11.0.0.1",
            "[2001:db8::1]",
            "[::ffff:8.8.8.8]",
            "example.com",
            "local",
            "pi.local.evil.com",
            "10.0.0.1.evil.com",
            "localhost",
            "0x7f.1",
            "010.0.0.1",
        )) {
            assertEquals(host, AddressProblem.PLAIN_HTTP_NOT_PRIVATE, problem("http://$host", plain = true))
        }
    }

    @Test
    fun violation_isCheckedForRequests_notOnlyForTheUi() {
        assertNull(ServerAddress.violation("https://8.8.8.8/api".toHttpUrl(), allowPlainHttp = false))
        assertEquals(AddressProblem.PLAIN_HTTP_OFF, ServerAddress.violation("http://10.0.0.1/api".toHttpUrl(), false))
        assertEquals(
            AddressProblem.PLAIN_HTTP_NOT_PRIVATE,
            ServerAddress.violation("http://8.8.8.8/".toHttpUrl(), true),
        )
        assertNull(ServerAddress.violation("http://10.0.0.1/".toHttpUrl(), true))
    }

    @Test
    fun isPrivateHost_doesNotResolveNames() {
        assertFalse(ServerAddress.isPrivateHost("intranet"))
        assertTrue(ServerAddress.isPrivateHost("192.168.1.1"))
    }
}
