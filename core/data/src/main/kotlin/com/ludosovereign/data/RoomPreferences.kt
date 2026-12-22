package com.ludosovereign.data

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

/** Player name and online-room choices. Missing keys always read as these defaults. */
data class RoomSettings(
    /** Shown on the board and to friends in a room; empty until the player types one. */
    val displayName: String = "",
    val lastCode: String = "",
    /** Relay address typed in the app; empty = the one built into this app. */
    val serverUrl: String = "",
    val startMuted: Boolean = false,
    val speakerOn: Boolean = true,
)

private const val SCHEMA = 1
private val schemaKey = intPreferencesKey("schema_version")

/**
 * Stamps the schema version. When a key changes meaning, raise [SCHEMA] and convert old values here;
 * unknown and missing keys are harmless, so plain additions need no migration.
 */
private object SchemaMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = (currentData[schemaKey] ?: 0) < SCHEMA
    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply { this[schemaKey] = SCHEMA }
    override suspend fun cleanUp() = Unit
}

// A file of its own: the offline settings store is never read or rewritten by online features.
private val Context.roomStore: DataStore<Preferences> by preferencesDataStore("room_prefs", produceMigrations = { listOf(SchemaMigration) })

class RoomPreferences(private val context: Context) {
    private object K {
        val name = stringPreferencesKey("display_name")
        val code = stringPreferencesKey("last_code")
        val server = stringPreferencesKey("server_url")
        val muted = booleanPreferencesKey("start_muted")
        val speaker = booleanPreferencesKey("speaker_on")
        val memberId = stringPreferencesKey("member_id")
        val memberToken = stringPreferencesKey("member_token")
    }

    val settings: Flow<RoomSettings> = context.roomStore.data.map(::read)

    private fun read(p: Preferences): RoomSettings {
        val d = RoomSettings()
        return RoomSettings(p[K.name] ?: d.displayName, p[K.code] ?: d.lastCode, p[K.server] ?: d.serverUrl,
            p[K.muted] ?: d.startMuted, p[K.speaker] ?: d.speakerOn)
    }

    suspend fun update(transform: (RoomSettings) -> RoomSettings) {
        context.roomStore.edit { p ->
            val n = transform(read(p))
            p[K.name] = n.displayName.trim().take(MAX_NAME); p[K.code] = n.lastCode; p[K.server] = n.serverUrl.trim()
            p[K.muted] = n.startMuted; p[K.speaker] = n.speakerOn
        }
    }

    /** This install's stable room id and secret, created on first use, so a restart gets its seat back. */
    suspend fun identity(): Pair<String, String> {
        context.roomStore.edit { p ->
            if (p[K.memberId] == null || p[K.memberToken] == null) {
                p[K.memberId] = UUID.randomUUID().toString()
                p[K.memberToken] = UUID.randomUUID().toString()
            }
        }
        val p = context.roomStore.data.first()
        return p.getValue(K.memberId) to p.getValue(K.memberToken)
    }

    private fun <T> Preferences.getValue(k: Preferences.Key<T>): T = checkNotNull(this[k])

    companion object { const val MAX_NAME = 20 }
}
