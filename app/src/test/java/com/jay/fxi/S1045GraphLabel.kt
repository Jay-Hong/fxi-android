package com.jay.fxi

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals

/**
 * S10-45 renamed the KRX graph line on screen and S10-46 gave it its own colour, after the HEAD traces were frozen. The
 * traces stay as they were captured; this carries the approved name and colour over them before they are compared: the label
 * and the colour of a [GraphSeriesStyle] object, in the one column that draws the line. The server's own label
 * (FreeGraphSeries, PreparedSeries) is not renamed.
 *
 * [GraphSeriesStyle]: com.jay.fxi.ui.graph.GraphSeriesStyle
 */
internal object S1045GraphLabel {
    private const val COLUMN = "USD-tether"
    private const val RENAMED = 10
    private val before = JsonPrimitive("krx.usd-krw-futures")
    private val after = JsonPrimitive("달러선물")
    private val colourBefore = JsonPrimitive(0xFFE8EAED)
    private val colourAfter = JsonPrimitive(0xFF7C3AED)

    /** [columns] with the approved name and colour, failing unless they are exactly the [RENAMED] styles of [COLUMN]. */
    fun approved(row: String, columns: JsonObject): JsonObject {
        val renamed = mutableMapOf<String, Int>()
        fun rename(column: String, node: JsonElement): JsonElement = when (node) {
            is JsonArray -> JsonArray(node.map { rename(column, it) })
            is JsonObject -> if (node["type"] == JsonPrimitive("GraphSeriesStyle") && node["label"] == before) {
                assertEquals("contract($row/S10-46): the frozen KRX style had the fallback colour", colourBefore, node["colorHex"])
                renamed[column] = (renamed[column] ?: 0) + 1
                JsonObject(node + mapOf("label" to after, "colorHex" to colourAfter))
            } else {
                JsonObject(node.mapValues { (_, value) -> rename(column, value) })
            }
            else -> node
        }
        val result = JsonObject(columns.mapValues { (column, trace) -> rename(column, trace) })
        assertEquals("contract($row/S10-45): the approved rename touches exactly the drawn KRX labels", mapOf(COLUMN to RENAMED), renamed)
        return result
    }
}
