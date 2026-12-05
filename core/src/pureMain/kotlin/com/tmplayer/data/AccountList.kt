package com.tmplayer.data

import com.tmplayer.json.JSONArray
import com.tmplayer.json.JSONObject
import kotlin.random.Random

/**
 * One Telegram account profile on this device.
 *
 * [folder] names the profile's own folders, beside the platform's ([AccountDirs.beside]); null is
 * the platform's folders themselves, which is the login adopted in place on upgrade.
 */
data class Profile(
    val id: String,
    val folder: String?,
    val telegramId: Long = 0L,
    val name: String = "",
    val photo: String? = null,
    val createdAt: Long = 0L,
    val adding: Boolean = false,
    val pin: String? = null,
    val pinFailures: Int = 0,
    val pinWaitLeftMs: Long = 0L,
    val pinWaitStamp: Long = 0L,
    val label: String? = null,
) {
    val adopted: Boolean get() = folder == null
    val signedIn: Boolean get() = telegramId != 0L
    val shownName: String get() = label?.takeIf { it.isNotBlank() } ?: name
}

data class AccountList(
    val profiles: List<Profile>,
    val activeId: String,
    val switchingTo: String? = null,
    val trash: List<String> = emptyList(),
) {
    val active: Profile? get() = byId(activeId) ?: profiles.firstOrNull()

    fun byId(id: String): Profile? = profiles.firstOrNull { it.id == id }

    fun replace(profile: Profile): AccountList =
        copy(profiles = profiles.map { if (it.id == profile.id) profile else it })
}

data class AccountStamp(val generation: Long, val folder: String?)

object AccountRules {
    const val MAX = 3
    const val ADOPTED_ID = "main"
    private const val FOLDER_LENGTH = 6
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    private val NAME = Regex("[a-z0-9]{1,16}")

    fun adopted(now: Long): AccountList =
        AccountList(listOf(Profile(id = ADOPTED_ID, folder = null, createdAt = now)), ADOPTED_ID)

    fun validName(name: String): Boolean = NAME.matches(name)

    fun canAdd(list: AccountList): Boolean = list.profiles.size < MAX

    const val LABEL_MAX = 32

    fun cleanLabel(raw: String): String? =
        raw.filter { !it.isISOControl() }.trim().take(LABEL_MAX).trim().takeIf { it.isNotEmpty() }

    fun newFolder(list: AccountList, random: Random = Random.Default): String {
        val taken = list.profiles.mapNotNull { it.folder }.toSet() + list.trash + list.profiles.map { it.id }
        while (true) {
            val name = "p" + (1..FOLDER_LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
            if (name !in taken) return name
        }
    }

    fun sharedCeiling(ceiling: Long, sleeping: Long): Long =
        (ceiling - sleeping.coerceAtLeast(0L)).coerceAtLeast(ceiling / 4)

    fun sameTelegram(list: AccountList, telegramId: Long, exceptId: String): Profile? =
        if (telegramId == 0L) null else list.profiles.firstOrNull { it.id != exceptId && it.telegramId == telegramId }

    fun removed(list: AccountList, profile: Profile, nextId: String = list.activeId): AccountList {
        val left = list.profiles.filter { it.id != profile.id }
        val next = nextId.takeIf { id -> left.any { it.id == id } } ?: left.firstOrNull()?.id ?: list.activeId
        return list.copy(
            profiles = left,
            activeId = next,
            trash = (list.trash + (profile.folder ?: "")).distinct(),
        )
    }

    fun recovered(list: AccountList): AccountList {
        var out = list
        if (out.switchingTo != null) out = out.copy(switchingTo = null)
        for (half in out.profiles.filter { it.adding }) {
            if (out.profiles.size <= 1) break
            out = removed(out, half, out.activeId.takeIf { it != half.id } ?: out.profiles.first { it.id != half.id }.id)
        }
        if (out.byId(out.activeId) == null) out.profiles.firstOrNull()?.let { out = out.copy(activeId = it.id) }
        return out
    }
}

object AccountCodec {
    private const val VERSION = 1
    private const val NAME_MAX = 128
    private const val PATH_MAX = 1024
    private const val PIN_MAX = 256

    fun encode(list: AccountList): String = JSONObject()
        .put("v", VERSION)
        .put("active", list.activeId)
        .put("switchingTo", list.switchingTo ?: JSONObject.NULL)
        .put("trash", JSONArray(list.trash))
        .put("profiles", JSONArray(list.profiles.map { p ->
            JSONObject()
                .put("id", p.id)
                .put("folder", p.folder ?: JSONObject.NULL)
                .put("telegramId", p.telegramId)
                .put("name", p.name)
                .put("photo", p.photo ?: JSONObject.NULL)
                .put("createdAt", p.createdAt)
                .put("adding", p.adding)
                .put("pin", p.pin ?: JSONObject.NULL)
                .put("pinFailures", p.pinFailures)
                .put("pinWaitLeftMs", p.pinWaitLeftMs)
                .put("pinWaitStamp", p.pinWaitStamp)
                .put("label", p.label ?: JSONObject.NULL)
        }))
        .toString()

    fun decode(text: String): AccountList? {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (json.optInt("v", -1) != VERSION) return null
        val entries = json.optJSONArray("profiles") ?: return null
        val profiles = ArrayList<Profile>()
        for (i in 0 until entries.length()) {
            if (profiles.size >= AccountRules.MAX) break
            val p = runCatching { entries.optJSONObject(i) }.getOrNull() ?: continue
            val profile = runCatching { profileOf(p) }.getOrNull() ?: continue
            if (profiles.any { it.id == profile.id || (profile.folder != null && it.folder == profile.folder) }) continue
            if (profile.folder == null && profiles.any { it.folder == null }) continue
            profiles += profile
        }
        if (profiles.isEmpty()) return null
        val active = text(json, "active")?.takeIf { id -> profiles.any { it.id == id } } ?: profiles.first().id
        val to = text(json, "switchingTo")?.takeIf { id -> profiles.any { it.id == id } }
        val trashed = json.optJSONArray("trash")
        val trash = (0 until (trashed?.length() ?: 0)).mapNotNull { i ->
            (runCatching { trashed?.opt(i) }.getOrNull() as? String)?.takeIf { it.isEmpty() || AccountRules.validName(it) }
        }.filter { name -> profiles.none { (it.folder ?: "") == name } }.distinct().take(AccountRules.MAX * 4)
        return AccountList(profiles, active, to, trash)
    }

    private fun profileOf(p: JSONObject): Profile? {
        val id = text(p, "id")?.takeIf(AccountRules::validName) ?: return null
        val folder = text(p, "folder")
        if (folder != null && !AccountRules.validName(folder)) return null
        return Profile(
            id = id,
            folder = folder,
            telegramId = p.optLong("telegramId", 0L).takeIf { it > 0L } ?: 0L,
            name = text(p, "name").orEmpty().take(NAME_MAX),
            photo = text(p, "photo")?.takeIf { it.isNotBlank() && it.length <= PATH_MAX },
            createdAt = p.optLong("createdAt", 0L).coerceAtLeast(0L),
            adding = p.optBoolean("adding", false),
            pin = text(p, "pin")?.takeIf { it.isNotBlank() && it.length <= PIN_MAX },
            pinFailures = p.optInt("pinFailures", 0).coerceIn(0, 10_000),
            pinWaitLeftMs = p.optLong("pinWaitLeftMs", 0L).coerceIn(0L, ProfilePin.WAIT_MS),
            pinWaitStamp = p.optLong("pinWaitStamp", 0L),
            label = text(p, "label")?.let(AccountRules::cleanLabel),
        )
    }

    private fun text(json: JSONObject, key: String): String? = json.opt(key) as? String
}

object ProfilePin {
    const val TRIES = 5
    const val WAIT_MS = 30_000L

    fun set(profile: Profile, pin: String?): Profile? {
        if (pin == null) return profile.copy(pin = null, pinFailures = 0, pinWaitLeftMs = 0L, pinWaitStamp = 0L)
        if (!PinHash.isValid(pin)) return null
        return profile.copy(pin = PinHash.hash(pin), pinFailures = 0, pinWaitLeftMs = 0L, pinWaitStamp = 0L)
    }

    fun waitLeft(profile: Profile, now: Long): Long {
        if (profile.pin == null) return 0L
        val served = if (now >= profile.pinWaitStamp) now - profile.pinWaitStamp else 0L
        return (profile.pinWaitLeftMs.coerceIn(0L, WAIT_MS) - served).coerceAtLeast(0L)
    }

    fun triesLeft(failures: Int): Int = TRIES - (failures.coerceAtLeast(0) % TRIES)

    fun check(profile: Profile, pin: String, now: Long): Pair<Profile, PinCheck> {
        val stored = profile.pin ?: return profile to PinCheck.NoPin
        val served = if (now >= profile.pinWaitStamp) now - profile.pinWaitStamp else 0L
        val left = (profile.pinWaitLeftMs.coerceIn(0L, WAIT_MS) - served).coerceAtLeast(0L)
        if (left > 0) return profile.copy(pinWaitLeftMs = left, pinWaitStamp = now) to PinCheck.Waiting(left)
        if (PinHash.verify(pin, stored)) {
            return profile.copy(pinFailures = 0, pinWaitLeftMs = 0L, pinWaitStamp = 0L) to PinCheck.Right
        }
        val count = profile.pinFailures + 1
        val wait = if (count % TRIES == 0) WAIT_MS else 0L
        val next = profile.copy(pinFailures = count, pinWaitLeftMs = wait, pinWaitStamp = now)
        return next to PinCheck.Wrong(PinAttempts(count, if (wait > 0) now + wait else 0L))
    }
}
