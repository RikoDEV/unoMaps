package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChargingTest {
    private val answer = """[
      {"ID": 7, "AddressInfo": {"Latitude": 52.2310, "Longitude": 21.0122}},
      {"ID": 9, "AddressInfo": {"Latitude": 52.22975, "Longitude": 21.0122},
       "OperatorInfo": {"Title": "(Unknown Operator)"}, "UsageCost": "2.50 PLN/kWh", "NumberOfPoints": 2,
       "StatusType": {"IsOperational": false}, "DateLastVerified": "2026-03-09T10:00:00Z",
       "DataProvider": {"Title": "Open Charge Map Contributors", "License": "CC BY 4.0"},
       "Connections": [
         {"ConnectionType": {"Title": "Type 2"}, "PowerKW": 22, "Quantity": 1},
         {"ConnectionType": {"Title": "CCS (Type 2)"}, "PowerKW": 50},
         {"ConnectionType": {"Title": "Type 2"}, "PowerKW": 22, "Quantity": 2},
         {"PowerKW": 3}
       ]}
    ]"""

    @Test
    fun theNearestStationIsReadWithItsPlugsAndTerms() {
        val charging = stationAt(parseStations(answer), Point(52.2297, 21.0122))!!
        assertEquals(listOf(Connector("CCS (Type 2)", 50.0, 1), Connector("Type 2", 22.0, 3)), charging.connectors)
        assertEquals(2, charging.points)
        assertNull(charging.operator)
        assertEquals("2.50 PLN/kWh", charging.cost)
        assertEquals(true, charging.down)
        assertEquals("2026-03-09", charging.checked)
        assertEquals("Open Charge Map Contributors", charging.source)
        assertEquals("CC BY 4.0", charging.licence)
        assertEquals("https://openchargemap.org/site/poi/details/9", charging.page)
    }

    @Test
    fun aStationFurtherOffIsNotTakenForThisOne() {
        assertNull(stationAt(parseStations(answer), Point(52.24, 21.0122)))
        assertNull(stationAt(parseStations("[]"), Point(52.2297, 21.0122)))
        assertEquals("CCS", shortPlug("CCS (Type 2)"))
    }
}
