package com.assetstudio.unity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SerializedReferenceResolverTest {
    private fun header(
        objects: List<SerializedObjectInfo> = emptyList(),
        references: List<SerializedExternalReference> = emptyList()
    ) = SerializedFileHeader(
        metadataSize = 1,
        fileSize = 256,
        formatVersion = 19,
        dataOffset = 20,
        endian = "Little endian",
        unityVersion = "2021.3.0f1",
        targetPlatform = 13,
        typeTreeEnabled = true,
        headerSize = 20,
        types = listOf(SerializedTypeInfo(28, -1, "texture-hash", emptyList())),
        objects = objects,
        metadataParsed = true,
        externalReferences = references
    )

    @Test
    fun resolvesLocalPointerInSourceFile() {
        val source = header(objects = listOf(SerializedObjectInfo(42L, 0, 16, 0, 28)))
        val resolved = SerializedReferenceResolver.resolve(
            SerializedObjectPointer(0, 42L), source, "level.assets", emptyList()
        )
        assertEquals("level.assets", resolved.fileName)
        assertEquals(42L, resolved.objectInfo.pathId)
        assertEquals(28, resolved.typeInfo.classId)
    }

    @Test
    fun resolvesExternalPointerUsingOneBasedReferenceIndex() {
        val source = header(references = listOf(
            SerializedExternalReference("001122", 0, "archive:/CAB-1/sharedassets0.assets")
        ))
        val target = header(objects = listOf(SerializedObjectInfo(987L, 4, 24, 0, 28)))
        val resolved = SerializedReferenceResolver.resolve(
            SerializedObjectPointer(1, 987L),
            source,
            "level0",
            listOf(SerializedFileCandidate("sharedassets0.assets", target))
        )
        assertEquals("sharedassets0.assets", resolved.fileName)
        assertEquals(987L, resolved.objectInfo.pathId)
    }

    @Test
    fun rejectsMissingExternalFileInsteadOfGuessing() {
        val source = header(references = listOf(
            SerializedExternalReference("", 0, "sharedassets0.assets")
        ))
        assertFailsWith<IllegalStateException> {
            SerializedReferenceResolver.resolve(
                SerializedObjectPointer(1, 5L), source, "level0", emptyList()
            )
        }
    }

    @Test
    fun rejectsAmbiguousExternalFileNames() {
        val source = header(references = listOf(
            SerializedExternalReference("", 0, "sharedassets0.assets")
        ))
        val target = header(objects = listOf(SerializedObjectInfo(5L, 0, 8, 0, 28)))
        assertFailsWith<IllegalStateException> {
            SerializedReferenceResolver.resolve(
                SerializedObjectPointer(1, 5L),
                source,
                "level0",
                listOf(
                    SerializedFileCandidate("a/sharedassets0.assets", target),
                    SerializedFileCandidate("b/sharedassets0.assets", target)
                )
            )
        }
    }

    @Test
    fun rejectsMissingPathIdInResolvedFile() {
        val source = header(references = listOf(
            SerializedExternalReference("", 0, "sharedassets0.assets")
        ))
        assertFailsWith<IllegalStateException> {
            SerializedReferenceResolver.resolve(
                SerializedObjectPointer(1, 999L),
                source,
                "level0",
                listOf(SerializedFileCandidate("sharedassets0.assets", header()))
            )
        }
    }

    @Test
    fun rejectsNullAndNegativePointers() {
        val source = header()
        assertFailsWith<IllegalArgumentException> {
            SerializedReferenceResolver.resolve(
                SerializedObjectPointer(0, 0L), source, "level0", emptyList()
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SerializedReferenceResolver.resolve(
                SerializedObjectPointer(-1, 1L), source, "level0", emptyList()
            )
        }
    }
}
