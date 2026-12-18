package com.hawkyss.uniplayerplus.core

data class GameItem(
    val id: String,
    val title: String,
    val executablePath: String,
    val folderPath: String = "",
    val iconUri: String? = null,
    val engineType: String = "Unity",
    val lastPlayed: Long? = null
)

val sampleGames: List<GameItem> = listOf(
    GameItem(
        id = "sample-1",
        title = "Hollow Quest: Echoes of Dawn",
        executablePath = "/storage/emulated/0/UniPlayerPlus/Games/HollowQuest/HollowQuest.exe",
        folderPath = "/storage/emulated/0/UniPlayerPlus/Games/HollowQuest",
        iconUri = null,
        engineType = "Unity",
        lastPlayed = 1734500000000L
    ),
    GameItem(
        id = "sample-2",
        title = "Project Solaris",
        executablePath = "/storage/emulated/0/UniPlayerPlus/Games/ProjectSolaris/Solaris.exe",
        folderPath = "/storage/emulated/0/UniPlayerPlus/Games/ProjectSolaris",
        iconUri = null,
        engineType = "Unity",
        lastPlayed = 1734400000000L
    ),
    GameItem(
        id = "sample-3",
        title = "Pixel Drift Zero",
        executablePath = "/storage/emulated/0/UniPlayerPlus/Games/PixelDrift/DriftZero.exe",
        folderPath = "/storage/emulated/0/UniPlayerPlus/Games/PixelDrift",
        iconUri = null,
        engineType = "Unity",
        lastPlayed = null
    )
)
