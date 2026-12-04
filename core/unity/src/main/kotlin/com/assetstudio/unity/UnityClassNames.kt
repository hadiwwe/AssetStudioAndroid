package com.assetstudio.unity

/** Human-readable names for common UnityEngine serialized class IDs. */
object UnityClassNames {
    private val names = mapOf(
        1 to "GameObject",
        2 to "Component",
        4 to "Transform",
        5 to "TimeManager",
        20 to "Camera",
        21 to "Material",
        23 to "MeshRenderer",
        28 to "Texture2D",
        33 to "MeshFilter",
        43 to "Mesh",
        48 to "Shader",
        49 to "TextAsset",
        54 to "Rigidbody",
     )

    fun nameOf(classId: Int?): String =
        classId?.let { names[it] } ?: "Unknown Unity Object"
}
