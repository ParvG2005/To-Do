package daylight.store

/** Where the hosted assistant lives and how this build introduces itself.
 * [baseUrl] e.g. "http://127.0.0.1:18793"; [betaKey] is the build-time closed-beta key, used only to obtain an
 * install token; [platform] is "ios", "android" or "jvm"; [appVersion] is the app's version name. */
data class AssistantServerConfig(val baseUrl: String, val betaKey: String, val platform: String, val appVersion: String)

// Device-only assistant settings. They live outside the library records: no backup, restore, undo or prompt
// ever sees them.
internal object AssistantSettingKey {
    const val TIER = "tier"
    const val CONSENT = "consent"
    const val NOTICE_SHOWN = "noticeShown"
    const val INSTALL_ID = "installId"
    const val TOKEN = "token"
    const val TOKEN_EXPIRES = "tokenExpiresAt"
}

internal fun DaylightStore.assistantSetting(key: String): String? =
    db.assistantServerQueries.setting(key).executeAsOneOrNull()

internal fun DaylightStore.putAssistantSetting(key: String, value: String?) {
    if (value == null) db.assistantServerQueries.removeSetting(key) else db.assistantServerQueries.putSetting(key, value)
}
