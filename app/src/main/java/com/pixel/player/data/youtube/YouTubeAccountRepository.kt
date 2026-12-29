package com.pixel.player.data.youtube

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import androidx.core.content.edit
import com.metrolist.innertubex.models.AccountInfo
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.response.AccountMenuResponse
import com.pixel.player.data.preferences.YouTubePreferencesRepository
import com.pixel.player.data.preferences.openCredentialPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A signed-in YouTube Music session, harvested from the login WebView.
 * [cookie] is a secret: it is only ever stored encrypted and handed to
 * InnerTubeX, never logged.
 */
data class YouTubeSession(
    val cookie: String,
    val visitorData: String?,
    val dataSyncId: String?,
    val authUser: String,
    val delegatedSessionId: String?,
)

data class YouTubeAccountState(
    val isConnected: Boolean = false,
    val accountName: String? = null,
    val accountEmail: String? = null,
    val needsReauth: Boolean = false,
)

/**
 * Owns the YouTube Music account: the session cookie lives in
 * EncryptedSharedPreferences (the ListenBrainz/Navidrome credential pattern)
 * and is pushed into the shared InnerTube client whenever it changes.
 *
 * Signing in is optional. With no stored session every sync call fails
 * cleanly and search/play keep working as a guest.
 */
@Singleton
class YouTubeAccountRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: YouTubePreferencesRepository,
) {
    private val prefs: SharedPreferences =
        openCredentialPreferences(context, PREFS_NAME).prefs

    private val json = Json { ignoreUnknownKeys = true }

    private val _accountState = MutableStateFlow(
        YouTubeAccountState(
            isConnected = storedSession() != null,
            accountName = prefs.getString(KEY_ACCOUNT_NAME, null),
            accountEmail = prefs.getString(KEY_ACCOUNT_EMAIL, null),
            needsReauth = prefs.getBoolean(KEY_AUTH_INVALID, false),
        )
    )
    val accountState: StateFlow<YouTubeAccountState> = _accountState.asStateFlow()

    /** Guards [appliedSession] and the client session swap as one step. */
    private val sessionLock = Any()

    /** The session last pushed into the client, with the browse toggle used. */
    private var appliedSession: Pair<YouTubeSession, Boolean>? = null

    @Volatile
    private var useLoginForBrowse: Boolean = true

    init {
        // Keep the browse toggle live: flipping it re-applies the session so
        // the next search/browse carries (or drops) the login right away.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            preferences.useLoginForBrowse.collect { enabled ->
                if (enabled != useLoginForBrowse) {
                    useLoginForBrowse = enabled
                    ensureSessionApplied()
                }
            }
        }
    }

    fun isConnected(): Boolean = _accountState.value.isConnected

    /**
     * Validates [session] and stores it encrypted on success.
     *
     * A cookie without a SAPISID-family entry can never sign requests, so it
     * is rejected up front. The account menu then proves the session is
     * still alive: an explicit 401/403 means it expired and sign-in fails,
     * but a menu that merely fails to load or parse is not fatal — the
     * cookie shape is valid, so we connect without a name/email and let the
     * first sync surface any real problem.
     */
    suspend fun signIn(session: YouTubeSession): Result<Unit> {
        if (session.cookie.isBlank()) {
            return Result.failure(IllegalArgumentException("Empty YouTube session cookie"))
        }
        val client = YouTubeClientHolder.client
        applyToClient(session)
        if (!client.hasSapCookieAuth()) {
            restoreStoredSession()
            return Result.failure(
                IllegalStateException("YouTube session cookie has no SAPISID entry")
            )
        }
        val accountInfo = try {
            fetchAccountInfo()
        } catch (e: CancellationException) {
            restoreStoredSession()
            throw e
        } catch (e: SessionExpiredException) {
            restoreStoredSession()
            if (_accountState.value.isConnected) markNeedsReauth()
            return Result.failure(e)
        }
        prefs.edit {
            putString(KEY_COOKIE, session.cookie)
            putNullableString(KEY_VISITOR_DATA, session.visitorData)
            putNullableString(KEY_DATA_SYNC_ID, session.dataSyncId)
            putString(KEY_AUTH_USER, session.authUser)
            putNullableString(KEY_DELEGATED_SESSION_ID, session.delegatedSessionId)
            putNullableString(KEY_ACCOUNT_NAME, accountInfo?.name)
            putNullableString(KEY_ACCOUNT_EMAIL, accountInfo?.email)
            putBoolean(KEY_AUTH_INVALID, false)
        }
        synchronized(sessionLock) {
            appliedSession = session to useLoginForBrowse
        }
        _accountState.value = YouTubeAccountState(
            isConnected = true,
            accountName = accountInfo?.name,
            accountEmail = accountInfo?.email,
            needsReauth = false,
        )
        return Result.success(Unit)
    }

    /** Clears the account everywhere: stored session, client session, WebView cookies. */
    fun disconnect() {
        prefs.edit {
            remove(KEY_COOKIE)
            remove(KEY_VISITOR_DATA)
            remove(KEY_DATA_SYNC_ID)
            remove(KEY_AUTH_USER)
            remove(KEY_DELEGATED_SESSION_ID)
            remove(KEY_ACCOUNT_NAME)
            remove(KEY_ACCOUNT_EMAIL)
            remove(KEY_AUTH_INVALID)
        }
        synchronized(sessionLock) {
            appliedSession = null
            YouTubeClientHolder.client.replaceSession(
                cookie = null,
                visitorData = null,
                dataSyncId = null,
                authUser = "0",
                useLoginForBrowse = false,
                delegatedSessionId = null,
            )
        }
        wipeWebViewCookies()
        _accountState.value = YouTubeAccountState()
    }

    /**
     * Pushes the stored session into the shared client if it isn't already
     * there. Idempotent and cheap, so every sync/search/play path calls it
     * first; after [signIn]/[disconnect] the client is already in sync and
     * this is a no-op.
     */
    fun ensureSessionApplied() {
        val stored = storedSession() ?: return
        synchronized(sessionLock) {
            if (appliedSession == (stored to useLoginForBrowse)) return
            applyToClientLocked(stored)
            appliedSession = stored to useLoginForBrowse
        }
    }

    private fun applyToClient(session: YouTubeSession) {
        synchronized(sessionLock) { applyToClientLocked(session) }
    }

    private fun applyToClientLocked(session: YouTubeSession) {
        YouTubeClientHolder.client.replaceSession(
            cookie = session.cookie,
            visitorData = session.visitorData,
            dataSyncId = session.dataSyncId,
            authUser = session.authUser,
            useLoginForBrowse = useLoginForBrowse,
            delegatedSessionId = session.delegatedSessionId,
        )
    }

    /** Puts the previously stored session (or guest mode) back after a failed sign-in. */
    private fun restoreStoredSession() {
        synchronized(sessionLock) { appliedSession = null }
        val stored = storedSession()
        if (stored != null) {
            ensureSessionApplied()
        } else {
            synchronized(sessionLock) {
                YouTubeClientHolder.client.replaceSession(
                    cookie = null,
                    visitorData = null,
                    dataSyncId = null,
                    authUser = "0",
                    useLoginForBrowse = false,
                    delegatedSessionId = null,
                )
            }
        }
    }

    private fun storedSession(): YouTubeSession? {
        val cookie = prefs.getString(KEY_COOKIE, null)?.takeIf { it.isNotBlank() }
            ?: return null
        return YouTubeSession(
            cookie = cookie,
            visitorData = prefs.getString(KEY_VISITOR_DATA, null),
            dataSyncId = prefs.getString(KEY_DATA_SYNC_ID, null),
            authUser = prefs.getString(KEY_AUTH_USER, null) ?: "0",
            delegatedSessionId = prefs.getString(KEY_DELEGATED_SESSION_ID, null),
        )
    }

    /**
     * Name/email from the account menu, or null when the menu can't be read.
     * Throws [SessionExpiredException] only on an explicit 401/403.
     */
    private suspend fun fetchAccountInfo(): AccountInfo? {
        val response = try {
            YouTubeClientHolder.client.accountMenu(YouTubeClient.WEB_REMIX)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "YouTube account menu request failed; connecting without a name")
            return null
        }
        if (response.status.value == 401 || response.status.value == 403) {
            throw SessionExpiredException()
        }
        if (!response.status.isSuccess()) {
            Timber.w("YouTube account menu returned %s; connecting without a name", response.status)
            return null
        }
        return try {
            val menu = json.decodeFromString<AccountMenuResponse>(response.bodyAsText())
            menu.actions.firstNotNullOfOrNull { action ->
                action.openPopupAction?.popup?.multiPageMenuRenderer?.header
                    ?.activeAccountHeaderRenderer?.toAccountInfo()
            }?.takeIf { it.name.isNotBlank() && it.name != "Unknown" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "YouTube account menu did not parse; connecting without a name")
            null
        }
    }

    private fun markNeedsReauth() {
        prefs.edit { putBoolean(KEY_AUTH_INVALID, true) }
        _accountState.value = _accountState.value.copy(needsReauth = true)
    }

    /**
     * Expires every cookie the login WebView left on YouTube/Google origins,
     * so the next sign-in starts clean instead of silently reusing the old
     * account. Other origins' cookies are untouched.
     */
    private fun wipeWebViewCookies() {
        try {
            val cookieManager = CookieManager.getInstance()
            for (origin in COOKIE_ORIGINS) {
                val cookies = cookieManager.getCookie(origin) ?: continue
                for (pair in cookies.split(';')) {
                    val name = pair.substringBefore('=').trim()
                    if (name.isEmpty()) continue
                    cookieManager.setCookie(
                        origin,
                        "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/",
                    )
                }
            }
            cookieManager.flush()
        } catch (e: Exception) {
            // No WebView in this process yet, or cookies unavailable: the
            // stored session is already gone, which is the part that matters.
            Timber.w(e, "YouTube WebView cookie wipe failed")
        }
    }

    private fun SharedPreferences.Editor.putNullableString(key: String, value: String?) {
        if (value != null) putString(key, value) else remove(key)
    }

    private class SessionExpiredException :
        IllegalStateException("YouTube session expired; sign in again")

    private companion object {
        const val PREFS_NAME = "youtube_prefs"
        const val KEY_COOKIE = "cookie"
        const val KEY_VISITOR_DATA = "visitor_data"
        const val KEY_DATA_SYNC_ID = "data_sync_id"
        const val KEY_AUTH_USER = "auth_user"
        const val KEY_DELEGATED_SESSION_ID = "delegated_session_id"
        const val KEY_ACCOUNT_NAME = "account_name"
        const val KEY_ACCOUNT_EMAIL = "account_email"
        const val KEY_AUTH_INVALID = "auth_invalid"

        val COOKIE_ORIGINS = listOf(
            "https://music.youtube.com",
            "https://www.youtube.com",
            "https://youtube.com",
            "https://accounts.google.com",
            "https://www.google.com",
            "https://google.com",
        )
    }
}
