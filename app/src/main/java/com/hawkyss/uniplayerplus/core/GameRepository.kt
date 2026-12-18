package com.hawkyss.uniplayerplus.core

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class GameRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadGames(): List<GameItem> {
        if (!prefs.contains(KEY_GAMES)) {
            saveGames(emptyList())
            return emptyList()
        }

        val rawJson = prefs.getString(KEY_GAMES, "[]") ?: "[]"
        return try {
            val array = JSONArray(rawJson)
            val parsed = buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        GameItem(
                            id = obj.optString("id"),
                            title = obj.optString("title"),
                            executablePath = obj.optString("executablePath"),
                            folderPath = obj.optString("folderPath"),
                            saveFolderPath = obj.optString("saveFolderPath"),
                            iconUri = obj.optString("iconUri").takeIf { it.isNotBlank() && it != "null" },
                            engineType = obj.optString("engineType", "Unity").ifBlank { "Unity" },
                            lastPlayed = if (obj.has("lastPlayed") && !obj.isNull("lastPlayed")) {
                                obj.optLong("lastPlayed")
                            } else {
                                null
                            }
                        )
                    )
                }
            }
            val cleaned = parsed.filterNot {
                it.id in LEGACY_SAMPLE_IDS &&
                    it.executablePath.startsWith("/storage/emulated/0/UniPlayerPlus/Games/")
            }
            if (cleaned.size != parsed.size) {
                saveGames(cleaned)
            }
            cleaned
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveGames(games: List<GameItem>) {
        val array = JSONArray()
        games.forEach { game ->
            val obj = JSONObject().apply {
                put("id", game.id)
                put("title", game.title)
                put("executablePath", game.executablePath)
                put("folderPath", game.folderPath)
                put("saveFolderPath", game.saveFolderPath)
                put("iconUri", game.iconUri ?: JSONObject.NULL)
                put("engineType", game.engineType)
                put("lastPlayed", game.lastPlayed ?: JSONObject.NULL)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_GAMES, array.toString()).apply()
    }

    fun addGame(game: GameItem): List<GameItem> {
        val updated = loadGames() + game
        saveGames(updated)
        return updated
    }

    fun updateGame(game: GameItem): List<GameItem> {
        val updated = loadGames().map { if (it.id == game.id) game else it }
        saveGames(updated)
        return updated
    }

    fun deleteGame(id: String): List<GameItem> {
        val updated = loadGames().filterNot { it.id == id }
        saveGames(updated)
        return updated
    }

    fun removeMissingGames(): Pair<List<GameItem>, Int> {
        val current = loadGames()
        val existing = current.filter { isExecutableAccessible(it.executablePath) }
        val removedCount = current.size - existing.size
        if (removedCount > 0) {
            saveGames(existing)
        }
        return existing to removedCount
    }

    private fun isExecutableAccessible(path: String): Boolean {
        if (path.isBlank()) return false
        return if (path.startsWith("content://")) {
            try {
                val uri = Uri.parse(path)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            } catch (_: Exception) {
                false
            }
        } else {
            val file = File(path)
            file.exists() && file.isFile
        }
    }

    companion object {
        private const val PREFS_NAME = "uniplayerplus_games_prefs"
        private const val KEY_GAMES = "games_json"
        private val LEGACY_SAMPLE_IDS = setOf("sample-1", "sample-2", "sample-3")
    }
}
