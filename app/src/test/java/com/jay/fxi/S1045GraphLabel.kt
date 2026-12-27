package com.jay.fxi

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals

/**
 * S10-45 renamed the KRX graph line on screen, after the HEAD traces were frozen. The traces stay as they were captured;
 * this carries the one approved rename over them before they are compared: the label of a [GraphSeriesStyle] object, in the
 * one column that draws the line. The server's own label (FreeGraphSeries, PreparedSeries) is not renamed.
 *
 * [GraphSeriesStyle]: com.jay.fxi.ui.graph.GraphSeriesStyle
 */
internal object S1045GraphLabel {
    private const val COLUMN = "USD-tether"
    private const val RENAMED = 10
    private val before = JsonPrimitive("krx.usd-krw-futures")
    private val after = JsonPrimitive("달러선물")

    /** [columns] with the approved rename, failing unless it is exactly the [RENAMED] labels of [COLUMN]. */
    fun approved(row: String, columns: JsonObject): JsonObject {
        val renamed = mutableMapOf<String, Int>()
        fun rename(column: String, node: JsonElement): JsonElement = when (node) {
            is JsonArray -> JsonArray(node.map { rename(column, it) })
            is JsonObject -> JsonObject(node.mapValues { (key, value) ->
                if (key == "label" && value == before && node["type"] == JsonPrimitive("GraphSeriesStyle")) {
                    renamed[column] = (renamed[column] ?: 0) + 1
                    after
                } else {
                    rename(column, value)
                }
            })
            else -> node
        }
        val result = JsonObject(columns.mapValues { (column, trace) -> rename(column, trace) })
        assertEquals("contract($row/S10-45): the approved rename touches exactly the drawn KRX labels", mapOf(COLUMN to RENAMED), renamed)
        return result
    }
}
