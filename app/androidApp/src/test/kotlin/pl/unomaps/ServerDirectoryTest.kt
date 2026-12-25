package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerDirectoryTest {
    private val node = "https://node.example/ohttp"
    private val issuer = "https://relay.example/issuer#" + "a".repeat(64)

    @Test
    fun aLinkCarriesANodeAndItsIssuer() {
        assertEquals(ServerPair(node, issuer), serverLink(linkTo(node, issuer), false))
    }

    @Test
    fun onlyOneSafeAddressIsTakenFromElsewhere() {
        assertTrue(acceptableAddress(node, false))
        assertFalse(acceptableAddress("http://node.example/ohttp", false))
        assertTrue(acceptableAddress("http://10.0.2.2:8787/ohttp", true))
        assertFalse(acceptableAddress("https://relay.example/node", false))
        assertFalse(acceptableAddress("$node,https://other.example/ohttp", false))
        assertFalse(acceptableAddress("$node\nhttps://other.example/ohttp", false))
        assertFalse(acceptableAddress("https://node.example@other.example/ohttp", false))
        assertNull(serverLink(linkTo(node, "file:///etc/passwd"), false))
        assertNull(serverLink("unomaps://server?node=%zz", false))
    }

    @Test
    fun aListLeavesOutWhatCannotBeUsed() {
        val list = parseServerList(
            """{"updated":5,"servers":[{"node":"$node","issuer":"$issuer","name":"One"},{"node":"ftp://x"},7]}""",
            false,
        )
        assertEquals(5L, list.updated)
        assertEquals(listOf(ServerPair(node, issuer, "One")), list.servers)
    }

    @Test
    fun aNodeTakesAnIssuerWhenItTrustsOneOfItsKeys() {
        assertEquals(Takes.Yes, takes(listOf("a"), listOf("a", "b")))
        assertEquals(Takes.No, takes(listOf("c"), listOf("a")))
        assertEquals(Takes.Unknown, takes(null, listOf("a")))
        assertEquals(Takes.Unknown, takes(listOf("a"), null))
    }
}
