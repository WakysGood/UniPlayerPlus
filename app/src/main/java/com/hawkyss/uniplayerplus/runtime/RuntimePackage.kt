package com.hawkyss.uniplayerplus.runtime

enum class RuntimeType(
    val displayName: String,
    val folderName: String
) {
    WINE("Wine", "wine"),
    BOX64("Box64", "box64"),
    DXVK("DXVK", "dxvk"),
    TURNIP("Turnip", "turnip")
}

data class RuntimePackage(
    val id: String,
    val name: String,
    val type: RuntimeType,
    val version: String,
    val installed: Boolean,
    val sizeMb: Float,
    val localPath: String? = null,
    val downloadUrl: String? = null,
    val extractedPath: String? = null,
    val githubRepo: String? = null,
    val assetFilter: String? = null,
    val bundledAssetPath: String? = null
)
