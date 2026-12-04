package com.assetstudio.unity

/**
 * A SerializedFile that is available to the current import session.
 * The header contains its object table; object payloads remain on disk.
 */
data class SerializedFileCandidate(
    val name: String,
    val header: SerializedFileHeader
)

data class SerializedResolvedObject(
    val fileName: String,
    val header: SerializedFileHeader,
    val objectInfo: SerializedObjectInfo,
    val typeInfo: SerializedTypeInfo
)

/**
 * Resolves Unity PPtr values. fileID 0 addresses the source SerializedFile;
 * positive fileIDs are one-based indexes into its External References table.
 *
 * Resolution is deliberately strict: ambiguous file names are rejected rather
 * than silently selecting the wrong asset.
 */
object SerializedReferenceResolver {
    fun resolve(
        pointer: SerializedObjectPointer,
        sourceHeader: SerializedFileHeader,
        sourceName: String,
        availableFiles: List<SerializedFileCandidate>
    ): SerializedResolvedObject {
        require(pointer.fileId >= 0) { "Negative PPtr file ID is invalid" }
        require(pointer.pathId != 0L) { "PPtr Path ID is null" }

        val targetName: String
        val targetHeader: SerializedFileHeader

        if (pointer.fileId == 0) {
            targetName = sourceName
            targetHeader = sourceHeader
        } else {
            val referenceIndex = pointer.fileId - 1
            val reference = sourceHeader.externalReferences.getOrNull(referenceIndex)
                ?: error("External reference index $referenceIndex is outside the reference table")

            val referencedLeaf = reference.path
                .replace('\\', '/')
                .substringAfterLast('/')
                .trim()
            require(referencedLeaf.isNotEmpty()) { "External reference path is empty" }

            val matches = availableFiles.filter {
                it.name.substringAfterLast('/').substringAfterLast('\\')
                    .equals(referencedLeaf, ignoreCase = true) &&
                    it.header.metadataParsed
            }
            when (matches.size) {
                0 -> error("Referenced SerializedFile was not imported: $referencedLeaf")
                1 -> {
                    targetName = matches.single().name
                    targetHeader = matches.single().header
                }
                else -> error("External reference is ambiguous: $referencedLeaf matches ${matches.size} imported files")
            }
        }

        require(targetHeader.metadataParsed) { "Target SerializedFile metadata is unavailable: $targetName" }
        val targetObject = targetHeader.objects.firstOrNull { it.pathId == pointer.pathId }
            ?: error("Referenced Path ID ${pointer.pathId} was not found in $targetName")
        val targetType = targetHeader.types.getOrNull(targetObject.typeId)
            ?: error("Type metadata is missing for Path ID ${pointer.pathId} in $targetName")

        return SerializedResolvedObject(targetName, targetHeader, targetObject, targetType)
    }
}
