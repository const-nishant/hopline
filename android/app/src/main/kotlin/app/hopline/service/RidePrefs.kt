package app.hopline.service

import android.content.Context
import android.content.Intent
import android.util.Base64
import app.hopline.core.audio.TalkMode
import app.hopline.core.crypto.GroupKeys
import java.util.Random

/** Everything needed to join a group: the shared secret from the QR code plus display names. */
class GroupConfig(val secret: ByteArray, val groupName: String, val riderName: String) {
    init {
        require(secret.size == GroupKeys.SECRET_SIZE) { "group secret must be ${GroupKeys.SECRET_SIZE} bytes" }
    }

    fun toMap(): Map<String, Any> = mapOf("secret" to secret, "groupName" to groupName, "riderName" to riderName)

    fun writeTo(intent: Intent): Intent = intent
        .putExtra(EXTRA_SECRET, secret)
        .putExtra(EXTRA_GROUP, groupName)
        .putExtra(EXTRA_RIDER, riderName)

    companion object {
        private const val EXTRA_SECRET = "secret"
        private const val EXTRA_GROUP = "group"
        private const val EXTRA_RIDER = "rider"

        fun fromIntent(intent: Intent): GroupConfig? {
            val secret = intent.getByteArrayExtra(EXTRA_SECRET) ?: return null
            if (secret.size != GroupKeys.SECRET_SIZE) return null
            return GroupConfig(secret, intent.getStringExtra(EXTRA_GROUP).orEmpty(), intent.getStringExtra(EXTRA_RIDER).orEmpty())
        }
    }
}

/**
 * Small app-private settings: the last group (for one-tap rejoin), the talk mode, and the last
 * boot id used.
 *
 * The group secret is stored unencrypted in app-private storage; see LIMITS.md.
 */
class RidePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("hopline", Context.MODE_PRIVATE)

    var lastGroup: GroupConfig?
        get() {
            val secret = prefs.getString(KEY_SECRET, null) ?: return null
            val bytes = Base64.decode(secret, Base64.NO_WRAP)
            if (bytes.size != GroupKeys.SECRET_SIZE) return null
            return GroupConfig(bytes, prefs.getString(KEY_GROUP, "").orEmpty(), prefs.getString(KEY_RIDER, "").orEmpty())
        }
        set(value) {
            prefs.edit().apply {
                if (value == null) {
                    remove(KEY_SECRET)
                    remove(KEY_GROUP)
                    remove(KEY_RIDER)
                } else {
                    putString(KEY_SECRET, Base64.encodeToString(value.secret, Base64.NO_WRAP))
                    putString(KEY_GROUP, value.groupName)
                    putString(KEY_RIDER, value.riderName)
                }
            }.apply()
        }

    /** Speak alerts and signals; when off they only chime. */
    var spokenAlerts: Boolean
        get() = prefs.getBoolean(KEY_SPOKEN, true)
        set(value) = prefs.edit().putBoolean(KEY_SPOKEN, value).apply()

    /** Use the headset's media button to talk or mute; experimental, so off until chosen. */
    var helmetButton: Boolean
        get() = prefs.getBoolean(KEY_HELMET, false)
        set(value) = prefs.edit().putBoolean(KEY_HELMET, value).apply()

    /** Share this phone's GPS position with the group and show where riders are. */
    var locationSharing: Boolean
        get() = prefs.getBoolean(KEY_LOCATION, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCATION, value).apply()

    /** Watch the accelerometer for a crash; off until the rider opts in. */
    var crashDetection: Boolean
        get() = prefs.getBoolean(KEY_CRASH, false)
        set(value) = prefs.edit().putBoolean(KEY_CRASH, value).apply()

    var talkMode: TalkMode
        get() = TalkMode.entries.firstOrNull { it.name == prefs.getString(KEY_MODE, null) } ?: TalkMode.VOICE_ACTIVATED
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    /**
     * Returns a boot id larger than any this install used before: wall-clock milliseconds in the
     * high bits plus 16 random bits, bumped past the previous value if the clock went backwards.
     */
    fun nextBootId(nowMs: Long, random: Random): Long {
        val candidate = (nowMs shl 16) or random.nextInt(0x10000).toLong()
        val next = maxOf(candidate, prefs.getLong(KEY_BOOT, 0) + 1)
        prefs.edit().putLong(KEY_BOOT, next).apply()
        return next
    }

    private companion object {
        const val KEY_SECRET = "group_secret"
        const val KEY_GROUP = "group_name"
        const val KEY_RIDER = "rider_name"
        const val KEY_MODE = "talk_mode"
        const val KEY_BOOT = "boot_id"
        const val KEY_SPOKEN = "spoken_alerts"
        const val KEY_HELMET = "helmet_button"
        const val KEY_LOCATION = "location_sharing"
        const val KEY_CRASH = "crash_detection"
    }
}
