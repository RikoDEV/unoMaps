package pl.unomaps

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class ReviewsTest {
    private val cafe = Place("El Cafétero", "", Point(52.2187698, 21.0179844), kind = "amenity=cafe")

    /** Shaped as the service answers, cut to what is read. */
    private val answer = """{"reviews":[
        {"signature":"one","payload":{"iat":100,"sub":"geo:52.2187698,21.0179844?q=El%20Cafetero&u=30","rating":75,
          "opinion":"Good coffee","metadata":{"nickname":"ola"}}},
        {"signature":"two","original_sub":"geo:52.2187,21.0180?u=10&q=El%20Cafetero","payload":{"iat":200,
          "sub":"urn:maresi:one","action":"edit","rating":100}},
        {"signature":"gone","payload":{"iat":300,"sub":"urn:maresi:one","action":"report_abuse","opinion":"spam"}},
        {"signature":"web","payload":{"iat":1,"sub":"https://example.org","rating":0}}
    ]}"""

    @Test
    fun `reviews are read newest first and matched to the place by name and nearness`() {
        val found = parseReviews(answer)
        assertEquals(listOf("two", "one"), found.map { it.signature })
        assertEquals(listOf(5, 4), found.map { it.stars })
        assertEquals("ola", found.last().nickname)
        assertTrue(found.all { about(it, cafe) })
        assertFalse(about(found.first(), cafe.copy(name = "Another")))
        assertFalse(about(found.first(), cafe.copy(point = Point(52.23, 21.02))))
        assertEquals(Score(4.5, 2), score(found))
    }

    @Test
    fun `stars go to the hundred-point scale and back`() {
        assertEquals(listOf(0, 25, 50, 75, 100), (1..5).map(::rating))
        assertEquals((1..5).toList(), (1..5).map { stars(rating(it)) })
    }

    @Test
    fun `a place is written as a geo address`() {
        assertEquals("geo:52.2187698,21.0179844?q=El%20Caf%C3%A9tero&u=30", geoSubject(cafe.name, cafe.point))
        assertTrue(reviewable(cafe))
        assertFalse(reviewable(cafe.copy(kind = "highway=residential")))
    }

    @Test
    fun `a review is signed so that its own key verifies it`() {
        repeat(20) {
            val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()
            val (header, payload, signature) = reviewToken(keys, JSONObject().put("iat", 1).put("rating", 50)).split('.')
            val head = JSONObject(String(Base64.getUrlDecoder().decode(header)))
            assertEquals("ES256", head.getString("alg"))
            assertEquals("P-256", JSONObject(head.getString("jwk")).getString("crv"))
            val pem = head.getString("kid").removePrefix("-----BEGIN PUBLIC KEY-----").removeSuffix("-----END PUBLIC KEY-----")
            val public = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pem)))
            val raw = Base64.getUrlDecoder().decode(signature)
            assertEquals(64, raw.size)
            val verified = Signature.getInstance("SHA256withECDSAinP1363Format").run {
                initVerify(public)
                update("$header.$payload".toByteArray())
                verify(raw)
            }
            assertTrue(verified)
        }
    }
}
