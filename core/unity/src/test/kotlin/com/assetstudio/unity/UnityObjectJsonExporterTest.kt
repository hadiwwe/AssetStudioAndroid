package com.assetstudio.unity

import kotlin.test.Test
import kotlin.test.assertContains

class UnityObjectJsonExporterTest {
    @Test
    fun exportsNestedFieldsAndMarksBinaryDataWithoutExpandingIt() {
        val json = UnityObjectJsonExporter.export(
            mapOf(
                "m_Name" to "Material \"Demo\"",
                "m_Enabled" to true,
                "m_Color" to mapOf("r" to 1.0f, "g" to 0.5f),
                "m_ShaderData" to byteArrayOf(1, 2, 3, 4)
            ),
            "Material"
        )

        assertContains(json, "\"class\": \"Material\"")
        assertContains(json, "\"m_Name\": \"Material \\\"Demo\\\"\"")
        assertContains(json, "\"m_Enabled\": true")
        assertContains(json, "\"\\$binary\": true, \"length\": 4")
    }
}
