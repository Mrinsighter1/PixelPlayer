package com.pixel.player.data.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * YouTube Music sync toggles. All default to enabled — signing in is the
 * consent act; users turn a shelf off only when they don't want it mirrored.
 * With no account connected these values have no effect.
 */
@Singleton
class YouTubePreferencesRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    private object Keys {
        val SYNC_LIKED = booleanPreferencesKey("youtube_sync_liked")
        val SYNC_LIBRARY = booleanPreferencesKey("youtube_sync_library")
        val SYNC_PLAYLISTS = booleanPreferencesKey("youtube_sync_playlists")
        val USE_LOGIN_FOR_BROWSE = booleanPreferencesKey("youtube_use_login_for_browse")
    }

    val syncLiked: Flow<Boolean> = dataStore.data.map { it[Keys.SYNC_LIKED] ?: true }
    val syncLibrary: Flow<Boolean> = dataStore.data.map { it[Keys.SYNC_LIBRARY] ?: true }
    val syncPlaylists: Flow<Boolean> = dataStore.data.map { it[Keys.SYNC_PLAYLISTS] ?: true }
    val useLoginForBrowse: Flow<Boolean> =
        dataStore.data.map { it[Keys.USE_LOGIN_FOR_BROWSE] ?: true }

    suspend fun setSyncLiked(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_LIKED] = enabled }
    }

    suspend fun setSyncLibrary(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_LIBRARY] = enabled }
    }

    suspend fun setSyncPlaylists(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_PLAYLISTS] = enabled }
    }

    suspend fun setUseLoginForBrowse(enabled: Boolean) {
        dataStore.edit { it[Keys.USE_LOGIN_FOR_BROWSE] = enabled }
    }
}
