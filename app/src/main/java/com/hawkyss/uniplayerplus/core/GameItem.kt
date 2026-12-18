package com.hawkyss.uniplayerplus.core

data class GameItem(
    val id: String,
    val title: String,
    val executablePath: String,
    val folderPath: String = "",
    val saveFolderPath: String = "",
    val iconUri: String? = null,
    val engineType: String = "Unity",
    val lastPlayed: Long? = null
)
