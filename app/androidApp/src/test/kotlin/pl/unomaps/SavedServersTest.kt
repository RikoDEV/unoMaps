package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedServersTest {
    private val one = SavedServer("One", "https://node.one/ohttp", "https://issuer.one/ohttp")
    private val two = SavedServer("Two", "https://node.two/ohttp\nhttps://spare.two/ohttp", "")

    @Test fun keptAndReadBack() {
        assertEquals(listOf(one, two), savedFromJson(savedToJson(listOf(one, two))))
        assertEquals(emptyList<SavedServer>(), savedFromJson("not a list"))
        assertEquals(emptyList<SavedServer>(), savedFromJson("""[{"name":"empty"},7]"""))
    }

    @Test fun theOneInUseIsFoundByItsAddresses() {
        assertNull(inUse(listOf(one, two), "", ""))
        assertEquals(two, inUse(listOf(one, two), "https://node.two/ohttp, https://spare.two/ohttp", ""))
        assertNull(inUse(listOf(one), one.nodes, ""))
    }

    @Test fun whatWasTypedInBeforeIsNotLost() {
        assertEquals(listOf(one), withInUse(listOf(one), "", ""))
        assertEquals(listOf(one), withInUse(listOf(one), one.nodes, one.issuers))
        assertEquals(listOf(one, SavedServer("", "https://old/ohttp", "")), withInUse(listOf(one), "https://old/ohttp", ""))
    }

    @Test fun versionsAreComparedByProtocol() {
        assertEquals(Fit.Same, fit(SERVER_API))
        assertEquals(Fit.ServerOlder, fit(SERVER_API - 1))
        assertEquals(Fit.AppOlder, fit(SERVER_API + 1))
        assertEquals(Fit.Unsaid, fit(null))
    }
}
