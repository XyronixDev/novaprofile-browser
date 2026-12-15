package com.novaprofiles.app.util

import com.duckduckgo.history.api.HistoryEntry
import com.duckduckgo.history.impl.HistoryRepository
import com.duckduckgo.savedsites.api.SavedSitesRepository
import com.novaprofiles.app.data.Profile
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-profile history and bookmarks. The browser keeps one shared
 * history and one shared bookmarks store, so without this every
 * profile would see every other profile's traces. On profile
 * switch the outgoing profile's history and bookmarks are
 * snapshotted into its row and the incoming profile's snapshot
 * takes their place. Visit timestamps and bookmark folders do
 * not survive the swap (entries come back flat, in the root
 * folder) — the urls and titles do, which is what isolation
 * needs.
 */
object ProfileDataIsolation {

    private const val MAX_HISTORY = 500
    private const val MAX_BOOKMARKS = 500

    /** Serializes the browser's current history and bookmarks. */
    suspend fun snapshot(
        profile: Profile,
        history: HistoryRepository,
        savedSites: SavedSitesRepository
    ): Pair<String, String> {
        val historyJson = if (profile.saveHistory) {
            val entries = history.getHistory().first().take(MAX_HISTORY)
            JSONArray().apply {
                for (e in entries) {
                    put(
                        JSONObject()
                            .put("url", e.url.toString())
                            .put("title", e.title)
                            .put(
                                "query",
                                (e as? HistoryEntry.VisitedSERP)?.query ?: ""
                            )
                            .put("serp", e is HistoryEntry.VisitedSERP)
                    )
                }
            }.toString()
        } else {
            ""
        }
        val bookmarksJson = if (profile.saveBookmarks) {
            val bookmarks = savedSites.getBookmarks().first().take(MAX_BOOKMARKS)
            val favorites = savedSites.getFavorites().first().take(MAX_BOOKMARKS)
            JSONObject()
                .put(
                    "bookmarks",
                    JSONArray().apply {
                        for (b in bookmarks) {
                            put(JSONObject().put("url", b.url).put("title", b.title))
                        }
                    }
                )
                .put(
                    "favorites",
                    JSONArray().apply {
                        for (f in favorites) {
                            put(JSONObject().put("url", f.url).put("title", f.title))
                        }
                    }
                )
                .toString()
        } else {
            ""
        }
        return historyJson to bookmarksJson
    }

    /** Replaces the browser's history and bookmarks with the profile's. */
    suspend fun restore(
        profile: Profile,
        history: HistoryRepository,
        savedSites: SavedSitesRepository
    ) {
        history.clearHistory()
        if (profile.saveHistory && profile.historySnapshot.isNotBlank()) {
            val entries = JSONArray(profile.historySnapshot)
            for (i in 0 until entries.length()) {
                val e = entries.getJSONObject(i)
                history.saveToHistory(
                    url = e.optString("url"),
                    title = e.optString("title"),
                    query = e.optString("query").ifBlank { null },
                    isSerp = e.optBoolean("serp"),
                    tabId = "novaprofile"
                )
            }
        }
        for (b in savedSites.getBookmarks().first()) {
            savedSites.delete(b, deleteBookmark = true)
        }
        for (f in savedSites.getFavorites().first()) {
            savedSites.delete(f, deleteBookmark = false)
        }
        if (profile.saveBookmarks && profile.bookmarksSnapshot.isNotBlank()) {
            val root = JSONObject(profile.bookmarksSnapshot)
            val bookmarks = root.optJSONArray("bookmarks") ?: JSONArray()
            for (i in 0 until bookmarks.length()) {
                val b = bookmarks.getJSONObject(i)
                savedSites.insertBookmark(b.optString("url"), b.optString("title"))
            }
            val favorites = root.optJSONArray("favorites") ?: JSONArray()
            for (i in 0 until favorites.length()) {
                val f = favorites.getJSONObject(i)
                savedSites.insertFavorite(url = f.optString("url"), title = f.optString("title"))
            }
        }
    }
}
