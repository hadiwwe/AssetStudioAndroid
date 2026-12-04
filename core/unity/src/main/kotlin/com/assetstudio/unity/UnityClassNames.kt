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
        74 to "AnimationClip",
        83 to "AudioClip",
        90 to "Avatar",
        91 to "AnimatorController",
        95 to "Animator",
        114 to "MonoBehaviour",
        115 to "MonoScript",
        128 to "Font",
        137 to "SkinnedMeshRenderer",
        213 to "Sprite",
        224 to "RectTransform"
    )

    fun nameOf(classId: Int?): String =
        classId?.let { names[it] } ?: "Unknown Unity Object"
}
