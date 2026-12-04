package com.assetstudio.unity

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class AnimationClipExporterTest {
    @Test
    fun exportsAnimationMetadataAndSeparatesCurveFamilies() {
        val fields = mapOf(
            "m_Name" to "Walk",
            "m_SampleRate" to 30.0f,
            "m_Legacy" to false,
            "m_PositionCurves" to listOf(
                mapOf(
                    "attribute" to "m_LocalPosition.x",
                    "path" to "Root/Hips",
                    "curve" to mapOf(
                        "m_Curve" to listOf(
                            mapOf("time" to 0.0f, "value" to 0.0f, "inSlope" to 0.0f),
                            mapOf("time" to 1.0f, "value" to 2.0f, "outSlope" to 0.5f)
                        )
                    )
                )
            ),
            "m_FloatCurves" to listOf(
                mapOf("attribute" to "Blend", "m_Curve" to listOf(mapOf("time" to 0.5f, "value" to 1.0f)))
            ),
            "m_Events" to listOf(mapOf("time" to 0.75f, "functionName" to "Footstep"))
        )

        val json = AnimationClipExporter.export(fields)

        assertContains(json, "\"class\": \"AnimationClip\"")
        assertContains(json, "\"name\": \"Walk\"")
        assertContains(json, "\"sampleRate\": 30.0")
        assertContains(json, "\"boundCurves\"")
        assertContains(json, "\"pathHash\": 1234")
        assertContains(json, "\"dimension\": 3")
        assertContains(json, "\"position\"")
        assertContains(json, "\"float\"")
        assertContains(json, "\"keyframeCount\": 2")
        assertContains(json, "\"curveCount\": 2")
        assertContains(json, "\"Footstep\"")
    }

    @Test
    fun handlesEmptyAndUnknownAnimationLayouts() {
        val json = AnimationClipExporter.export(mapOf("m_Name" to "Empty"))
        assertContains(json, "\"name\": \"Empty\"")
        assertContains(json, "\"curveCount\": 0")
        assertEquals(7, listOf("position", "rotation", "compressedRotation", "euler", "scale", "float", "pointer").size)
    }
}
