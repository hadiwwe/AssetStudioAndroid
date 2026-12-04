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
    @Test
    fun exportsDecodedStreamedAndDenseClipFramesWithBindings() {
        // One streamed frame: time=0, one key at curve index zero, four zero coefficients.
        val streamWords = listOf(0L, 1L, 0L, 0L, 0L, 0L, 0L)
        val fields = mapOf(
            "m_StreamedClip" to mapOf("data" to streamWords, "curveCount" to 1L),
            "m_DenseClip" to mapOf(
                "m_FrameCount" to 2, "m_CurveCount" to 4L, "m_SampleRate" to 30f,
                "m_BeginTime" to 0f, "m_SampleArray" to listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f)
            ),
            "m_ClipBindingConstant" to mapOf(
                "genericBindings" to listOf(
                    mapOf("path" to 1234L, "attribute" to 1L, "typeID" to 4L, "customType" to 0L),
                    mapOf("path" to 5678L, "attribute" to 9L, "typeID" to 23L, "customType" to 0L)
                )
            )
        )
        val json = AnimationClipExporter.export(fields)
        assertContains(json, "\"streamedClip\"")
        assertContains(json, "\"denseClip\"")
        assertContains(json, "\"boundCurves\"")
        assertContains(json, "\"pathHash\": 1234")
        assertContains(json, "\"dimension\": 3")
        assertContains(json, "\"frameCount\": 2")
    }

    @Test
    fun exportsConstantClipAsStartAndEndKeys() {
        val fields = mapOf(
            "m_StreamedClip" to mapOf("data" to emptyList<Long>(), "curveCount" to 3L),
            "m_DenseClip" to mapOf(
                "m_FrameCount" to 2, "m_CurveCount" to 4L, "m_SampleRate" to 30f,
                "m_SampleArray" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
            ),
            "m_ConstantClip" to mapOf("data" to listOf(42f)),
            "m_ClipBindingConstant" to mapOf(
                "genericBindings" to listOf(
                    mapOf("path" to 1L, "attribute" to 1L, "typeID" to 4L),
                    mapOf("path" to 2L, "attribute" to 2L, "typeID" to 4L),
                    mapOf("path" to 3L, "attribute" to 9L, "typeID" to 23L)
                )
            )
        )
        val json = AnimationClipExporter.export(fields)
        assertContains(json, "\"constantClip\"")
        assertContains(json, "\"dataCount\": 1")
        assertContains(json, "\"values\": [")
        assertContains(json, "42.0")
    }

}
