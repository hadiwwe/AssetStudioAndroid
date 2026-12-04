package com.assetstudio.unity

import kotlin.test.Test
import kotlin.test.assertContains

class MeshObjExporterTest {
    @Test
    fun exportsTriangleMeshWithFloat32PositionsAnd16BitIndices() {
        val vertexData = byteArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, -128, 63, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, -128, 63, 0, 0, 0, 0
        )
        val fields = mapOf(
            "m_VertexData" to mapOf(
                "m_VertexCount" to 3,
                "m_Channels" to listOf(
                    mapOf("stream" to 0, "offset" to 0, "format" to 0, "dimension" to 3)
                ),
                "m_DataSize" to vertexData
            ),
            "m_IndexFormat" to 0,
            "m_IndexBuffer" to byteArrayOf(0, 0, 1, 0, 2, 0),
            "m_SubMeshes" to listOf(
                mapOf("firstByte" to 0, "indexCount" to 3, "topology" to 0, "baseVertex" to 0)
            )
        )

        val obj = MeshObjExporter.export(fields)

        assertContains(obj, "v 0.0 0.0 0.0")
        assertContains(obj, "v 1.0 0.0 0.0")
        assertContains(obj, "v 0.0 1.0 0.0")
        assertContains(obj, "f 1 2 3")
    }
}
