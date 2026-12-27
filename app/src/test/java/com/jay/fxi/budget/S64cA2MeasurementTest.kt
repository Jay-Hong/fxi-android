package com.jay.fxi.budget

import java.io.File
import java.security.MessageDigest
import org.junit.Test

/** 독립 작업의 선택 한 건만 허용한다. 변이는 원 D18의 고정 patch를 적용한 별도 사본이다. */
class S64cA2MeasurementTest {
    @Test fun fresh() {
        val selection = checkNotNull(System.getProperty("s64c.a2.selection"))
        val (row, variant) = S64cA2Selection.parse(selection)
        val source = File("src/test/java/com/jay/fxi/budget/S64cI1D18.kt").readBytes()
        val actual = MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) }
        check(actual == S64cA2Selection.sources.getValue(variant)) { "precondition(A2):source" }
        println("S64C-A2 selection=$selection D18=$actual")
        S64cAssembly.isolated {
            PremiumGraphCutoverAcceptanceTest().runA2(S64cA2(row, variant))
        }
    }
}

internal object S64cA2Selection {
    val sources = mapOf(
        "normal" to "f32c0a1c2bbbd32bbcd6c8de472c6b412e1a4fa092133cae6341cdb75ce3e409",
        "m008" to "c3b99d0b39fb6754213e2e554112f6275c60c069564ea1843e0e7b2a05268fc4",
        "m009" to "8f3f30e4c667d53f6f5b7f5e165a180ebcad5769092b557d09ad2f46cb3d707d"
    )
    fun parse(value: String): Pair<String, String> {
        require(value in setOf("C03.normal", "C04.normal", "C12.normal", "C04.m008", "C04.m009"))
        return value.substringBefore('.') to value.substringAfter('.')
    }
}
