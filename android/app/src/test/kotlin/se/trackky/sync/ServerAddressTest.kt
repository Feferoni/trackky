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

    private fun check(
        scheme: String = "https",
        host: String,
        port: String = "",
        plain: Boolean = false,
    ) = ServerAddress.check(AddressParts(scheme, host, port), plain)

    @Test
    fun split_givesHostAndPort_andDropsTheDefaultPort() {
        assertEquals(AddressParts("https", "192.168.1.50", ""), ServerAddress.split("https://192.168.1.50"))
        assertEquals(AddressParts("https", "192.168.1.50", ""), ServerAddress.split("https://192.168.1.50:443"))
        assertEquals(AddressParts("https", "pi.local", "8443"), ServerAddress.split(" https://pi.local:8443/ "))
        assertEquals(AddressParts("http", "192.168.1.50", ""), ServerAddress.split("http://192.168.1.50:80"))
        assertEquals(AddressParts("http", "10.0.0.2", "8080"), ServerAddress.split("http://10.0.0.2:8080"))
        assertEquals(AddressParts("https", "fd00::1", "8443"), ServerAddress.split("https://[fd00::1]:8443"))
        assertEquals(AddressParts("https", "pi.local", "9"), ServerAddress.split("pi.local:9"))
        assertEquals(AddressParts("https", "pi.local", ""), ServerAddress.split("pi.local"))
    }

    @Test
    fun migration_ofAStoredUrl_roundTripsToTheSameServer() {
        for (stored in listOf(
            "https://192.168.1.50",
            "https://pi.local:8443",
            "http://10.0.0.2:8080",
            "https://[fd00::1]:8443",
        )) {
            val rebuilt = ServerAddress.build(ServerAddress.split(stored))
            val a = (ServerAddress.parse(stored, true) as AddressCheck.Valid).url
            val b = (ServerAddress.parse(rebuilt, true) as AddressCheck.Valid).url
            assertEquals(stored, a, b)
        }
    }

    @Test
    fun build_bracketsIpv6_andOmitsAnEmptyPort() {
        assertEquals("https://[fd00::1]:8443", ServerAddress.build(AddressParts("https", "fd00::1", "8443")))
        assertEquals("https://pi.local", ServerAddress.build(AddressParts("https", " pi.local ", " ")))
        assertEquals("", ServerAddress.build(AddressParts("https", " ", "8443")))
    }

    @Test
    fun portValidation_acceptsOneTo65535_only() {
        for (port in listOf(
            "",
            "1",
            "443",
            "8443",
            "65535",
        )) {
            assertNull(port, (check(host = "pi.local", port = port) as? AddressCheck.Invalid)?.problem)
        }
        for (port in listOf("0", "65536", "99999", "123456", "-1", "80a", "1.5", " x")) {
            assertEquals(
                port,
                AddressProblem.BAD_PORT,
                (check(host = "pi.local", port = port) as AddressCheck.Invalid).problem,
            )
        }
    }

    @Test
    fun emptyPort_meansTheSchemeDefault() {
        assertEquals(443, (check(host = "pi.local") as AddressCheck.Valid).url.port)
        assertEquals(80, (check("http", "192.168.1.5", plain = true) as AddressCheck.Valid).url.port)
    }

    @Test
    fun hostAndPort_stillEnforceThePlainHttpRules() {
        assertEquals(
            AddressProblem.PLAIN_HTTP_OFF,
            (check("http", "192.168.1.5", "8080") as AddressCheck.Invalid).problem,
        )
        assertEquals(
            AddressProblem.PLAIN_HTTP_NOT_PRIVATE,
            (check("http", "8.8.8.8", plain = true) as AddressCheck.Invalid).problem,
        )
        assertNull((check("http", "192.168.1.5", "8080", plain = true) as? AddressCheck.Invalid)?.problem)
        assertEquals(AddressProblem.EMPTY, (check(host = "", port = "8443") as AddressCheck.Invalid).problem)
        assertEquals(AddressProblem.NOT_A_URL, (check(host = "a b") as AddressCheck.Invalid).problem)
        assertEquals(AddressProblem.EXTRA_PARTS, (check(host = "pi.local/path") as AddressCheck.Invalid).problem)
    }

    private fun remoteProblem(text: String): AddressProblem? =
        (ServerAddress.parseRemote(text) as? AddressCheck.Invalid)?.problem

    @Test
    fun remoteAddress_acceptsHttpsHostsIpsAndPorts() {
        for (text in listOf(
            "https://100.64.1.2",
            "https://100.64.1.2:8443",
            "https://pi.tail1234.ts.net",
            "https://pi.tail1234.ts.net:8443",
            "https://[fd7a:115c:a1e0::1]:8443",
        )) {
            assertNull(text, remoteProblem(text))
        }
    }

    @Test
    fun remoteAddress_rejectionsAreTableDriven() {
        val cases =
            listOf(
                "" to AddressProblem.EMPTY,
                "http://100.64.1.2" to AddressProblem.REMOTE_NOT_HTTPS,
                "http://192.168.1.5" to AddressProblem.REMOTE_NOT_HTTPS, // no plain http, even if private
                "https://pi.ts.net/api" to AddressProblem.EXTRA_PARTS,
                "https://pi.ts.net/?a=b" to AddressProblem.EXTRA_PARTS,
                "https://u:p@pi.ts.net" to AddressProblem.EXTRA_PARTS,
                "https://pi.ts.net/#x" to AddressProblem.EXTRA_PARTS,
                "ftp://pi.ts.net" to AddressProblem.BAD_SCHEME,
                "https://pi.ts.net:0" to AddressProblem.NOT_A_URL,
                "https://pi.ts.net:70000" to AddressProblem.NOT_A_URL,
                "https://pi.ts.net:abc" to AddressProblem.NOT_A_URL,
            )
        for ((text, expected) in cases) assertEquals(text, expected, remoteProblem(text))
    }

    @Test
    fun remoteFields_checkThePortRange_andNeverAllowHttp() {
        fun check(
            host: String,
            port: String = "",
        ) = ServerAddress.checkRemote(AddressParts("https", host, port))
        assertTrue(check("100.64.1.2", "8443") is AddressCheck.Valid)
        assertEquals(AddressProblem.BAD_PORT, (check("100.64.1.2", "0") as AddressCheck.Invalid).problem)
        assertEquals(AddressProblem.BAD_PORT, (check("100.64.1.2", "65536") as AddressCheck.Invalid).problem)
        assertEquals(AddressProblem.EMPTY, (check("") as AddressCheck.Invalid).problem)
        assertEquals(
            AddressProblem.REMOTE_NOT_HTTPS,
            (ServerAddress.checkRemote(AddressParts("http", "192.168.1.5")) as AddressCheck.Invalid).problem,
        )
    }

    @Test
    fun theTailscaleRange_isNotAPrivateHost() {
        // Carriers use 100.64.0.0/10 too: plain http stays off for it.
        assertFalse(ServerAddress.isPrivateHost("100.64.1.2"))
        assertEquals(AddressProblem.PLAIN_HTTP_NOT_PRIVATE, problem("http://100.64.1.2", plain = true))
    }
}
