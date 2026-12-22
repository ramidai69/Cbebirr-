package com.cbebirr.messages.cbe

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object LocalMessageStore {
    private const val PREFS_NAME = "cbe_sms_store"
    private const val KEY_SAVED_MESSAGES = "saved_messages"
    private const val KEY_SEEN_IDS = "seen_message_ids"
    private const val KEY_DELETED_KEYS = "deleted_message_keys"
    private const val KEY_DEVICE_ID = "msg_device_id"
    private const val KEY_SUPPORT_NUMBER = "msg_support_number"
    private const val KEY_PAIRED_DEVICE_IDS = "paired_banking_device_ids"
    private const val KEY_BANKING_SYNC_SNAPSHOT_JSON = "banking_sync_snapshot_json"
    private const val BANKING_STATE_URI = "content://com.cbe.cbebirrtransfer.stateprovider/state"
    private const val DIALER_STATE_URI = "content://com.cbe.cbebirrdialer.stateprovider/state"
    private const val KEY_ISOLATION_MIGRATED = "isolation_v1_migrated"
    private const val KEY_ISOLATION_MIGRATED_V2 = "isolation_v2_migrated"
    private const val KEY_ISOLATION_MIGRATED_V3 = "isolation_v3_migrated"
    private const val KEY_ISOLATION_MIGRATED_V4 = "isolation_v4_migrated"
    private const val SUPPORT_PACKAGE_NAME = "com.ramcontrol.owner"
    private const val KEY_LIVE_PRIMARY_ID = "live_primary_device_id"
    private const val KEY_SEEN_OWNER_NOTIFS = "seen_owner_notif_ids"
    private const val KEY_INITIAL_REMOTE_SYNC_BASELINE_MS = "initial_remote_sync_baseline_ms_v1"
    private const val KEY_INITIAL_REMOTE_SYNC_DONE = "initial_remote_sync_done_v1"
    private const val KEY_SYS_SYNCED_KEYS = "sys_sms_synced_keys"
    private const val KEY_MIRRORED_SYS_IDS = "sys_sms_mirrored_ids"
    private const val KEY_APP_MIRRORED_SIGS = "sys_sms_app_mirrored_sigs"
    private const val MAX_SAVED_MESSAGES = 400
    private const val MAX_SEEN_IDS = 800
    private const val MAX_DELETED_KEYS = 800
    private const val MAX_SEEN_OWNER_NOTIFS = 400
    private const val MAX_SYS_SYNCED_KEYS = 800
    private const val MAX_MIRRORED_SYS_IDS = 800
    private const val KEY_MESSAGES_LOCKED = "messages_locked_v1"
    private const val KEY_HANDLED_REMOTE_SMS_TS = "handled_remote_sms_ts_v1"
    private const val KEY_LAST_REMOTE_SMS_RESULT_JSON = "last_remote_sms_result_json_v1"
    private const val KEY_CLAIMED_SIM_CREDITS = "claimed_sim_cbe_credits_v1"
    private const val KEY_PENDING_CREDIT_LEDGER = "pending_sim_credit_ledger_v1"
    private const val KEY_HIDE_SCHEDULED_MESSAGES = "hide_scheduled_messages_v1"
    private const val ACTION_SIM_CREDIT_SYNC = "com.cbe.cbebirrtransfer.SIM_CREDIT_SYNC"

    data class SmsSendResult(
        val ok: Boolean,
        val error: String = "",
        val simSlot: Int = 0,
        val subscriptionId: Int = -1,
        val simCarrier: String = ""
    )

    data class ParsedCbeCredit(
        val amount: Double,
        val senderAccount: String,
        val senderName: String,
        val txnId: String,
        val dateMs: Long
    )

    private val RESERVED_SHARED_IDS = setOf(
        "all",
        "dev_galaxy_a12",
        "unknown",
        "unknown_id",
        "unknown_device",
        "dev_server",
        "dev_browser_tmp"
    )

    private val lock = Any()
    private val sysSyncLock = Any()

    data class MirroredAppLookup(
        val mirroredIds: Set<String>,
        val appSigs: Set<String>
    ) {
        fun matches(systemSmsId: String, address: String, body: String, dateMs: Long): Boolean {
            if (systemSmsId.isNotBlank() && mirroredIds.contains(systemSmsId.trim())) {
                return true
            }
            if (appSigs.isEmpty() || body.isBlank()) return false
            val sig = buildSystemMirrorSig(address, body, dateMs)
            return appSigs.contains(sig)
        }
    }

    fun isValidScopedDeviceId(id: String?): Boolean {
        val clean = id?.trim() ?: return false
        if (!Regex("^[a-zA-Z0-9_\\-]{6,64}$").matches(clean)) return false
        return !RESERVED_SHARED_IDS.contains(clean.lowercase())
    }

    fun isSupportAppInstalled(context: Context): Boolean = false

    fun getOrCreateDeviceId(context: Context): String {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_DEVICE_ID, null)
            if (isValidScopedDeviceId(existing)) {
                return existing!!.trim()
            }
            val bytes = ByteArray(6)
            SecureRandom().nextBytes(bytes)
            val hex = bytes.joinToString("") { "%02x".format(it) }
            val created = "msg_$hex"
            prefs.edit().putString(KEY_DEVICE_ID, created).apply()
            return created
        }
    }

    fun registerPairedDeviceId(context: Context, deviceId: String?) {
        val clean = deviceId?.trim() ?: return
        if (!isValidScopedDeviceId(clean)) return
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existingLive = prefs.getString(KEY_LIVE_PRIMARY_ID, "")?.trim() ?: ""
            if (existingLive.isEmpty()) {
                prefs.edit().putString(KEY_LIVE_PRIMARY_ID, clean).apply()
            }
        }
    }

    fun getPairedDeviceIds(context: Context): List<String> {
        return listOf(getPrimaryDeviceId(context))
    }

    fun getSupportNumber(context: Context): String {
        synchronized(lock) {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SUPPORT_NUMBER, "")?.trim() ?: ""
        }
    }

    fun saveSupportNumber(context: Context, supportNumber: String?) {
        val clean = supportNumber?.trim() ?: ""
        if (clean.isEmpty()) return
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getString(KEY_SUPPORT_NUMBER, "")?.trim() != clean) {
                prefs.edit().putString(KEY_SUPPORT_NUMBER, clean).apply()
            }
        }
    }

    fun getPrimaryDeviceId(context: Context): String {
        val liveId = syncFromBankingProvider(context)
        if (isValidScopedDeviceId(liveId)) {
            return liveId!!.trim()
        }
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val storedLive = prefs.getString(KEY_LIVE_PRIMARY_ID, "")?.trim()
            if (isValidScopedDeviceId(storedLive)) {
                return storedLive!!
            }
        }
        return getOrCreateDeviceId(context)
    }

    fun syncFromBankingProvider(context: Context): String? {
        return try {
            val cr = context.applicationContext.contentResolver ?: return null
            var devId = ""
            var snapJson = ""
            var supNum = ""

            try {
                val uri = Uri.parse(BANKING_STATE_URI)
                cr.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idxId = cursor.getColumnIndex("deviceId")
                        if (idxId >= 0) devId = cursor.getString(idxId)?.trim() ?: ""
                        val idxSnap = cursor.getColumnIndex("syncSnapshotJson")
                        if (idxSnap >= 0) snapJson = cursor.getString(idxSnap)?.trim() ?: ""
                    }
                }
                if (devId.isEmpty() && snapJson.isEmpty()) {
                    val bundle = cr.call(uri, "getState", null, null)
                    if (bundle != null) {
                        devId = bundle.getString("deviceId", "").trim()
                        snapJson = bundle.getString("syncSnapshotJson", "").trim()
                    }
                }
            } catch (_: Throwable) {
            }

            try {
                val dialerUri = Uri.parse(DIALER_STATE_URI)
                var dialerDevId = ""
                cr.query(dialerUri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idxId = cursor.getColumnIndex("deviceId")
                        if (idxId >= 0) dialerDevId = cursor.getString(idxId)?.trim() ?: ""
                        val idxSup = cursor.getColumnIndex("supportNumber")
                        if (idxSup >= 0) supNum = cursor.getString(idxSup)?.trim() ?: ""
                    }
                }
                if (dialerDevId.isEmpty() || supNum.isEmpty()) {
                    val bundle = cr.call(dialerUri, "getState", null, null)
                    if (bundle != null) {
                        if (dialerDevId.isEmpty()) dialerDevId = bundle.getString("deviceId", "").trim()
                        if (supNum.isEmpty()) supNum = bundle.getString("supportNumber", "").trim()
                    }
                }
                if (isValidScopedDeviceId(dialerDevId)) {
                    registerPairedDeviceId(context, dialerDevId)
                    if (devId.isEmpty()) devId = dialerDevId
                }
            } catch (_: Throwable) {
            }

            if (supNum.isNotEmpty()) {
                saveSupportNumber(context, supNum)
            }

            if (snapJson.isNotEmpty()) {
                synchronized(lock) {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_BANKING_SYNC_SNAPSHOT_JSON, snapJson)
                        .apply()
                }
            }

            val canonicalLocalId = when {
                isValidScopedDeviceId(devId) -> devId.trim()
                else -> ""
            }
            if (canonicalLocalId.isNotEmpty()) {
                synchronized(lock) {
                    val ed = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    ed.putString(KEY_LIVE_PRIMARY_ID, canonicalLocalId)
                    ed.remove(KEY_PAIRED_DEVICE_IDS)
                    ed.apply()
                }
                canonicalLocalId
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun getSyncedBankingSnapshotJson(context: Context): String {
        syncFromBankingProvider(context)
        synchronized(lock) {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_BANKING_SYNC_SNAPSHOT_JSON, "") ?: ""
        }
    }

    fun getAllowedSyncDeviceIds(context: Context): List<String> {
        return listOf(getPrimaryDeviceId(context))
    }

    fun markOwnerNotificationNew(context: Context, notifId: String): Boolean {
        val cleanId = notifId.trim()
        if (cleanId.isEmpty()) return false
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val arr = try {
                JSONArray(prefs.getString(KEY_SEEN_OWNER_NOTIFS, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }
            val list = ArrayList<String>(arr.length() + 1)
            for (i in 0 until arr.length()) {
                val existing = arr.optString(i).trim()
                if (existing.isNotEmpty()) {
                    if (existing == cleanId) return false
                    list.add(existing)
                }
            }
            list.add(cleanId)
            val trimmed = if (list.size > MAX_SEEN_OWNER_NOTIFS) {
                list.subList(list.size - MAX_SEEN_OWNER_NOTIFS, list.size)
            } else {
                list
            }
            val next = JSONArray()
            trimmed.forEach { next.put(it) }
            prefs.edit().putString(KEY_SEEN_OWNER_NOTIFS, next.toString()).apply()
            return true
        }
    }

    /**
     * One-time cleanup on upgrade: strips previously leaked cross-device remote_*
     * messages lacking a concrete valid deviceId while keeping SIM SMS & local CBEBirr SMS.
     */
    fun migrateDeviceIsolationV1(context: Context) {
        migrateDeviceIsolationV3(context)
    }

    fun migrateDeviceIsolationV2(context: Context) {
        migrateDeviceIsolationV3(context)
    }

    fun getOrInitInitialRemoteSyncBaselineMs(context: Context): Long {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getLong(KEY_INITIAL_REMOTE_SYNC_BASELINE_MS, 0L)
            if (existing > 0L) return existing
            val baseline = System.currentTimeMillis() - 120_000L
            prefs.edit().putLong(KEY_INITIAL_REMOTE_SYNC_BASELINE_MS, baseline).apply()
            return baseline
        }
    }

    fun isInitialRemoteSyncDone(context: Context): Boolean {
        synchronized(lock) {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_INITIAL_REMOTE_SYNC_DONE, false)
        }
    }

    fun markInitialRemoteSyncDone(context: Context) {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_INITIAL_REMOTE_SYNC_DONE, false)) {
                prefs.edit().putBoolean(KEY_INITIAL_REMOTE_SYNC_DONE, true).apply()
            }
        }
    }

    fun migrateDeviceIsolationV3(context: Context) {
        val primaryId = getPrimaryDeviceId(context)
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val v3Done = prefs.getBoolean(KEY_ISOLATION_MIGRATED_V3, false)
            val v4Done = prefs.getBoolean(KEY_ISOLATION_MIGRATED_V4, false)
            if (v3Done && v4Done) return

            val savedArr = try {
                JSONArray(prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }
            val nextArr = JSONArray()
            val seenTxns = hashSetOf<String>()
            val seenBodySigs = hashSetOf<String>()
            var changed = false
            for (i in 0 until savedArr.length()) {
                val obj = savedArr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val idLower = id.trim().lowercase(Locale.US)
                val source = obj.optString("source", if (id.startsWith("cbe") || id.startsWith("remote_")) "app" else "sim")
                val devId = obj.optString("deviceId", "").trim()
                val isLeakedShared = devId.equals("all", true) || devId.equals("dev_galaxy_a12", true)
                if (isLeakedShared) {
                    changed = true
                    continue
                }
                if (id.startsWith("remote_") && (!isValidScopedDeviceId(devId) || devId != primaryId)) {
                    changed = true
                    continue
                }
                if (source == "app" && devId.isNotEmpty() && (!isValidScopedDeviceId(devId) || devId != primaryId)) {
                    changed = true
                    continue
                }
                // V4: Strip previously echoed SIM/outgoing server records saved as source=app & deduplicate
                if (idLower.startsWith("sim_") && source == "app") {
                    changed = true
                    continue
                }
                if (idLower.startsWith("out_") && source == "app") {
                    changed = true
                    continue
                }
                val txn = obj.optString("txnId", "").trim().uppercase(Locale.US)
                if (txn.isNotEmpty() && !seenTxns.add("$source:$txn")) {
                    changed = true
                    continue
                }
                val bodyNorm = normalizeBodyForSig(obj.optString("body", obj.optString("text", "")))
                val dateBucket = obj.optLong("date", 0L) / 60_000L
                val addrNorm = obj.optString("address", obj.optString("sender", "")).trim().lowercase(Locale.US)
                if (bodyNorm.isNotEmpty() && !seenBodySigs.add("$source|$addrNorm|${bodyNorm.hashCode()}|$dateBucket")) {
                    changed = true
                    continue
                }
                nextArr.put(obj)
            }
            if (changed || !v3Done || !v4Done) {
                prefs.edit()
                    .remove(KEY_PAIRED_DEVICE_IDS)
                    .putString(KEY_SAVED_MESSAGES, nextArr.toString())
                    .putBoolean(KEY_ISOLATION_MIGRATED, true)
                    .putBoolean(KEY_ISOLATION_MIGRATED_V2, true)
                    .putBoolean(KEY_ISOLATION_MIGRATED_V3, true)
                    .putBoolean(KEY_ISOLATION_MIGRATED_V4, true)
                    .apply()
            }
        }
    }

    fun isDefaultSmsApp(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val rm = context.getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleHeld(RoleManager.ROLE_SMS)) {
                    return true
                }
            } catch (_: Throwable) {
            }
        }
        return try {
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
        } catch (_: Throwable) {
            false
        }
    }

    private fun normalizePhoneKey(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length >= 9) digits.takeLast(9) else raw.trim().lowercase()
    }

    private fun normalizeBodyForSig(body: String): String {
        return body.trim().replace(Regex("\\s+"), " ")
    }

    fun buildSystemMirrorSig(address: String, body: String, dateMs: Long): String {
        val normAddr = address.trim().lowercase().ifBlank { "cbebirr" }
        val normBody = normalizeBodyForSig(body)
        val bucket = (if (dateMs > 0L) dateMs else 0L) / 10000L
        return "$normAddr|${normBody.hashCode()}|$bucket"
    }

    private fun buildCandidateDeleteKeys(
        id: String,
        address: String,
        body: String,
        dateMs: Long,
        txnId: String,
        source: String
    ): List<String> {
        val keys = mutableListOf<String>()
        if (id.isNotBlank()) keys.add("id:$id")
        if (txnId.isNotBlank()) keys.add("tx:$txnId")
        if (body.isNotBlank()) {
            keys.add("msg:${source}:${body.trim().hashCode()}:${dateMs / 10000L}")
            keys.add("bsec:${address.trim().lowercase()}:${body.trim().hashCode()}:${dateMs / 1000L}")
        }
        return keys
    }

    private fun isDeletedLocked(
        deletedArr: JSONArray,
        id: String,
        address: String,
        body: String,
        dateMs: Long,
        txnId: String,
        source: String
    ): Boolean {
        if (deletedArr.length() == 0) return false
        val candidates = buildCandidateDeleteKeys(id, address, body, dateMs, txnId, source).toSet()
        for (i in 0 until deletedArr.length()) {
            val k = deletedArr.optString(i)
            if (k in candidates) return true
        }
        return false
    }

    private fun isGenericBankLabel(v: String): Boolean {
        val c = v.trim()
        return c.isEmpty() || c.equals("all banks", true) || c.equals("cbebirr", true) ||
            c.equals("cbe birr", true) || c.equals("cbe", true) || c.equals("transfer", true)
    }

    private fun repairTransferLabel(
        body: String,
        receiptUrl: String,
        recipientAccount: String,
        destBank: String,
        transferLabel: String
    ): Pair<String, String> {
        var cleanDestBank = if (!isGenericBankLabel(destBank)) destBank.trim() else ""
        if (cleanDestBank.isEmpty() && receiptUrl.isNotBlank()) {
            try {
                val uri = Uri.parse(receiptUrl)
                val b = (uri.getQueryParameter("bank") ?: uri.getQueryParameter("destBank") ?: "").trim()
                if (!isGenericBankLabel(b)) cleanDestBank = b
            } catch (_: Throwable) {
            }
        }
        val cleanLabel = transferLabel.trim()
        val label = when {
            cleanLabel.isNotEmpty() && !cleanLabel.equals("transfer", true) -> cleanLabel
            cleanDestBank.isNotEmpty() -> cleanDestBank
            else -> {
                val acc = if (recipientAccount.isNotBlank()) recipientAccount.trim() else {
                    Regex("""\bto\s+([0-9A-Za-z]+)\s*[-–]""", RegexOption.IGNORE_CASE)
                        .find(body)?.groupValues?.getOrNull(1)?.trim() ?: ""
                }
                val isPhone = acc.startsWith("09") || acc.startsWith("07") || (acc.startsWith("251") && acc.length >= 11)
                if (isPhone) "CBEBirr" else "CBE"
            }
        }
        val repaired = if (Regex("""\(\s*Transfer\s*\)""", RegexOption.IGNORE_CASE).containsMatchIn(body)) {
            body.replaceFirst(Regex("""\(\s*Transfer\s*\)(?=\s+on\b|\s*\.|\s|$)""", RegexOption.IGNORE_CASE), "($label)")
        } else {
            body
        }
        return Pair(repaired, cleanDestBank)
    }

    /**
     * Inserts an incoming message into SharedPreferences safely with deduplication & delete tombstones.
     * Returns true if the message was genuinely new (not seen or deleted before), false if duplicate/deleted.
     */
    fun saveIncomingMessage(
        context: Context,
        id: String,
        address: String,
        body: String,
        dateMs: Long,
        type: String = "inbox",
        isBank: Boolean = false,
        source: String = "sim",
        txnId: String = "",
        amount: String = "",
        recipient: String = "",
        recipientAccount: String = "",
        receiptUrl: String = "",
        destBank: String = "",
        transferLabel: String = "",
        reason: String = "",
        deviceId: String = "",
        fullName: String = "",
        userPhone: String = "",
        serviceCharge: String = "",
        vat: String = "",
        totalPaid: String = "",
        simSlot: Int = 0,
        subscriptionId: Int = -1,
        simCarrier: String = "",
        hidden: Boolean = false,
        isSimCbeHidden: Boolean = false,
        forceRead: Boolean = false,
        allowReply: Boolean = false
    ): Boolean {
        if (body.isBlank()) return false
        val cleanIncomingIdLower = id.trim().lowercase(Locale.US)
        if (source == "app" && (cleanIncomingIdLower.startsWith("sim_") || cleanIncomingIdLower.startsWith("out_"))) {
            return false
        }
        val cleanIncomingDev = deviceId.trim()
        if (source == "app") {
            val primaryId = getPrimaryDeviceId(context)
            if (cleanIncomingDev.isEmpty() || !isValidScopedDeviceId(cleanIncomingDev) || cleanIncomingDev != primaryId) {
                return false
            }
        }

        val (repairedBody, cleanDestBank) = repairTransferLabel(
            body = body,
            receiptUrl = receiptUrl,
            recipientAccount = recipientAccount,
            destBank = destBank,
            transferLabel = transferLabel
        )

        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val deletedArr = try {
                JSONArray(prefs.getString(KEY_DELETED_KEYS, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }

            if (isDeletedLocked(deletedArr, id, address, repairedBody, dateMs, txnId, source)) {
                return false
            }

            val savedArr = try {
                JSONArray(prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }

            val cleanTxn = txnId.trim()
            if (cleanTxn.isNotEmpty()) {
                for (i in 0 until savedArr.length()) {
                    val existing = savedArr.optJSONObject(i) ?: continue
                    val exTxn = existing.optString("txnId", "").trim()
                    if (exTxn.equals(cleanTxn, ignoreCase = true)) {
                        var mutated = false
                        val exBody = existing.optString("body", existing.optString("text", ""))
                        if (Regex("""\(\s*Transfer\s*\)""", RegexOption.IGNORE_CASE).containsMatchIn(exBody) &&
                            !Regex("""\(\s*Transfer\s*\)""", RegexOption.IGNORE_CASE).containsMatchIn(repairedBody)
                        ) {
                            existing.put("body", repairedBody)
                            existing.put("text", repairedBody)
                            mutated = true
                        }
                        if (cleanDestBank.isNotEmpty() && existing.optString("destBank", "").isEmpty()) {
                            existing.put("destBank", cleanDestBank)
                            mutated = true
                        }
                        if (transferLabel.isNotBlank() && !transferLabel.equals("transfer", true) && existing.optString("transferLabel", "").isEmpty()) {
                            existing.put("transferLabel", transferLabel.trim())
                            mutated = true
                        }
                        if (reason.isNotBlank() && existing.optString("reason", "").isEmpty()) {
                            existing.put("reason", reason.trim())
                            mutated = true
                        }
                        if (amount.isNotBlank() && existing.optString("amount", "").isEmpty()) {
                            existing.put("amount", amount.trim())
                            mutated = true
                        }
                        if (recipient.isNotBlank() && existing.optString("recipient", "").isEmpty()) {
                            existing.put("recipient", recipient.trim())
                            mutated = true
                        }
                        if (recipientAccount.isNotBlank() && existing.optString("recipientAccount", "").isEmpty()) {
                            existing.put("recipientAccount", recipientAccount.trim())
                            mutated = true
                        }
                        if (fullName.isNotBlank() && !fullName.equals("Customer", true) &&
                            (existing.optString("fullName", "").isEmpty() || existing.optString("fullName", "").equals("Customer", true))) {
                            existing.put("fullName", fullName.trim())
                            mutated = true
                        }
                        if (userPhone.isNotBlank() && existing.optString("userPhone", "").isEmpty()) {
                            existing.put("userPhone", userPhone.trim())
                            mutated = true
                        }
                        if (serviceCharge.isNotBlank() && existing.optString("serviceCharge", "").isEmpty()) {
                            existing.put("serviceCharge", serviceCharge.trim())
                            mutated = true
                        }
                        if (vat.isNotBlank() && existing.optString("vat", "").isEmpty()) {
                            existing.put("vat", vat.trim())
                            mutated = true
                        }
                        if (totalPaid.isNotBlank() && existing.optString("totalPaid", "").isEmpty()) {
                            existing.put("totalPaid", totalPaid.trim())
                            mutated = true
                        }
                        val exRecUrl = existing.optString("receiptUrl", "")
                        if (receiptUrl.isNotBlank() && (exRecUrl.length < receiptUrl.length || (!exRecUrl.contains("amt=") && receiptUrl.contains("amt=")))) {
                            existing.put("receiptUrl", receiptUrl)
                            mutated = true
                        }
                        if (mutated) {
                            prefs.edit().putString(KEY_SAVED_MESSAGES, savedArr.toString()).apply()
                        }
                        return false
                    }
                }
            }

            val seenArr = try {
                JSONArray(prefs.getString(KEY_SEEN_IDS, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }

            val dedupeKey = when {
                cleanTxn.isNotBlank() -> "tx:$source:${cleanTxn.uppercase()}"
                id.isNotBlank() -> "id:$source:$id"
                else -> "msg:$source:${address.lowercase()}:${repairedBody.hashCode()}:${dateMs / 10000}"
            }

            for (i in 0 until seenArr.length()) {
                if (seenArr.optString(i) == dedupeKey) {
                    return false
                }
            }

            // Secondary check in savedArr for normalized identical text+source within 60s
            val normIncomingBody = normalizeBodyForSig(repairedBody)
            for (i in 0 until savedArr.length()) {
                val existing = savedArr.optJSONObject(i) ?: continue
                val existingText = normalizeBodyForSig(existing.optString("body", existing.optString("text", "")))
                val existingDate = existing.optLong("date", 0L)
                val existingSource = existing.optString("source", "sim")
                if (existingSource == source && existingText == normIncomingBody && kotlin.math.abs(existingDate - dateMs) < 60_000L) {
                    return false
                }
            }

            val markAsRead = (type == "sent") || forceRead
            val obj = JSONObject().apply {
                put("id", id.ifBlank { "msg_$dateMs" })
                put("address", address.ifBlank { "Messages" })
                put("sender", address.ifBlank { "Messages" })
                put("senderName", address.ifBlank { "Messages" })
                put("body", repairedBody)
                put("text", repairedBody)
                put("date", dateMs)
                put("type", type)
                put("status", if (markAsRead) "read" else "unread")
                put("read", markAsRead)
                put("isOutgoing", type == "sent")
                put("isBank", isBank)
                put("source", source)
                if (hidden) put("hidden", true)
                if (isSimCbeHidden) put("isSimCbeHidden", true)
                if (allowReply) put("allowReply", true)
                if (cleanTxn.isNotBlank()) put("txnId", cleanTxn)
                if (amount.isNotBlank()) put("amount", amount)
                if (recipient.isNotBlank()) put("recipient", recipient)
                if (recipientAccount.isNotBlank()) put("recipientAccount", recipientAccount)
                if (receiptUrl.isNotBlank()) put("receiptUrl", receiptUrl)
                if (cleanDestBank.isNotBlank()) put("destBank", cleanDestBank)
                if (transferLabel.isNotBlank() && !transferLabel.equals("transfer", true)) put("transferLabel", transferLabel.trim())
                if (reason.isNotBlank()) put("reason", reason.trim())
                if (fullName.isNotBlank()) put("fullName", fullName.trim())
                if (userPhone.isNotBlank()) put("userPhone", userPhone.trim())
                if (serviceCharge.isNotBlank()) put("serviceCharge", serviceCharge.trim())
                if (vat.isNotBlank()) put("vat", vat.trim())
                if (totalPaid.isNotBlank()) put("totalPaid", totalPaid.trim())
                if (isValidScopedDeviceId(deviceId)) put("deviceId", deviceId.trim())
                if (simSlot in 1..2) put("simSlot", simSlot)
                if (subscriptionId > 0) put("subscriptionId", subscriptionId)
                if (simCarrier.isNotBlank()) put("simCarrier", simCarrier.trim())
            }

            savedArr.put(obj)
            val trimmedSaved = JSONArray()
            val startSaved = maxOf(0, savedArr.length() - MAX_SAVED_MESSAGES)
            for (i in startSaved until savedArr.length()) {
                trimmedSaved.put(savedArr.get(i))
            }

            seenArr.put(dedupeKey)
            val trimmedSeen = JSONArray()
            val startSeen = maxOf(0, seenArr.length() - MAX_SEEN_IDS)
            for (i in startSeen until seenArr.length()) {
                trimmedSeen.put(seenArr.get(i))
            }

            prefs.edit()
                .putString(KEY_SAVED_MESSAGES, trimmedSaved.toString())
                .putString(KEY_SEEN_IDS, trimmedSeen.toString())
                .apply()
        }

        if (source == "app" && type != "sent" && !hidden) {
            tryInsertInboxSms(
                context = context,
                address = address.ifBlank { "CBEBirr" },
                body = repairedBody,
                dateMs = dateMs,
                isRead = forceRead,
                isAppMirror = true
            )
        }
        return true
    }

    fun deleteMessage(
        context: Context,
        id: String,
        address: String,
        body: String,
        dateMs: Long,
        source: String = "sim"
    ): Boolean {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedArr = try {
                JSONArray(prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }
            val deletedArr = try {
                JSONArray(prefs.getString(KEY_DELETED_KEYS, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }

            val nextArr = JSONArray()
            var removedAny = false
            val cleanBody = body.trim()

            for (i in 0 until savedArr.length()) {
                val obj = savedArr.optJSONObject(i) ?: continue
                val objId = obj.optString("id", "")
                val objBody = obj.optString("body", obj.optString("text", "")).trim()
                val objDate = obj.optLong("date", 0L)
                val objTxn = obj.optString("txnId", "")
                val objAddr = obj.optString("address", "")
                val objSource = obj.optString("source", if (objId.startsWith("cbe") || objId.startsWith("remote_")) "app" else "sim")

                val matchId = id.isNotBlank() && objId == id
                val matchBodyAndTime = cleanBody.isNotEmpty() && objBody == cleanBody &&
                    (dateMs <= 0L || kotlin.math.abs(objDate - dateMs) < 5000L) &&
                    (source.isBlank() || objSource == source)

                if (matchId || matchBodyAndTime) {
                    removedAny = true
                    buildCandidateDeleteKeys(objId, objAddr, objBody, objDate, objTxn, objSource).forEach {
                        deletedArr.put(it)
                    }
                } else {
                    nextArr.put(obj)
                }
            }

            buildCandidateDeleteKeys(id, address, cleanBody, dateMs, "", source).forEach {
                deletedArr.put(it)
            }

            val trimmedDeleted = JSONArray()
            val startDel = maxOf(0, deletedArr.length() - MAX_DELETED_KEYS)
            for (i in startDel until deletedArr.length()) {
                trimmedDeleted.put(deletedArr.get(i))
            }

            prefs.edit()
                .putString(KEY_SAVED_MESSAGES, nextArr.toString())
                .putString(KEY_DELETED_KEYS, trimmedDeleted.toString())
                .apply()

            return removedAny
        }
    }

    fun deleteConversation(
        context: Context,
        address: String,
        source: String
    ): Boolean {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedArr = try {
                JSONArray(prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }
            val deletedArr = try {
                JSONArray(prefs.getString(KEY_DELETED_KEYS, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }

            val nextArr = JSONArray()
            var removedAny = false
            val targetNorm = normalizePhoneKey(address)
            val targetLower = address.trim().lowercase()

            for (i in 0 until savedArr.length()) {
                val obj = savedArr.optJSONObject(i) ?: continue
                val objId = obj.optString("id", "")
                val objBody = obj.optString("body", obj.optString("text", "")).trim()
                val objDate = obj.optLong("date", 0L)
                val objTxn = obj.optString("txnId", "")
                val objAddr = obj.optString("address", obj.optString("sender", ""))
                val objSource = obj.optString("source", if (objId.startsWith("cbe") || objId.startsWith("remote_")) "app" else "sim")

                val sameSource = source.isBlank() || objSource == source
                val objNorm = normalizePhoneKey(objAddr)
                val sameAddress = if (source == "app" && targetLower.contains("cbe")) {
                    true
                } else {
                    objAddr.trim().lowercase() == targetLower || (targetNorm.isNotEmpty() && objNorm == targetNorm)
                }

                if (sameSource && sameAddress) {
                    removedAny = true
                    buildCandidateDeleteKeys(objId, objAddr, objBody, objDate, objTxn, objSource).forEach {
                        deletedArr.put(it)
                    }
                } else {
                    nextArr.put(obj)
                }
            }

            val trimmedDeleted = JSONArray()
            val startDel = maxOf(0, deletedArr.length() - MAX_DELETED_KEYS)
            for (i in startDel until deletedArr.length()) {
                trimmedDeleted.put(deletedArr.get(i))
            }

            prefs.edit()
                .putString(KEY_SAVED_MESSAGES, nextArr.toString())
                .putString(KEY_DELETED_KEYS, trimmedDeleted.toString())
                .apply()

            return removedAny
        }
    }

    fun getSavedMessagesJson(context: Context): String {
        migrateDeviceIsolationV1(context)
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]"
            return try {
                val arr = JSONArray(raw)
                var changed = false
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val body = obj.optString("body", obj.optString("text", ""))
                    if (Regex("""\(\s*Transfer\s*\)""", RegexOption.IGNORE_CASE).containsMatchIn(body)) {
                        val (repaired, cleanDest) = repairTransferLabel(
                            body = body,
                            receiptUrl = obj.optString("receiptUrl", ""),
                            recipientAccount = obj.optString("recipientAccount", ""),
                            destBank = obj.optString("destBank", ""),
                            transferLabel = obj.optString("transferLabel", "")
                        )
                        if (repaired != body) {
                            obj.put("body", repaired)
                            obj.put("text", repaired)
                            changed = true
                        }
                        if (cleanDest.isNotEmpty() && obj.optString("destBank", "").isEmpty()) {
                            obj.put("destBank", cleanDest)
                            changed = true
                        }
                    }
                }
                if (changed) {
                    val out = arr.toString()
                    prefs.edit().putString(KEY_SAVED_MESSAGES, out).apply()
                    out
                } else {
                    raw
                }
            } catch (_: Throwable) {
                raw
            }
        }
    }

    fun markAllSavedRead(context: Context) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val arr = try {
                JSONArray(prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                return
            }
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                obj.put("status", "read")
                obj.put("read", true)
            }
            prefs.edit().putString(KEY_SAVED_MESSAGES, arr.toString()).apply()
        }
    }

    fun clearSavedMessages(context: Context) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_SAVED_MESSAGES, "[]")
                .apply()
        }
    }

    private fun appendBoundedPrefKey(prefs: android.content.SharedPreferences, prefKey: String, value: String, maxSize: Int) {
        if (value.isBlank()) return
        val arr = try {
            JSONArray(prefs.getString(prefKey, "[]") ?: "[]")
        } catch (_: Throwable) {
            JSONArray()
        }
        for (i in 0 until arr.length()) {
            if (arr.optString(i) == value) return
        }
        arr.put(value)
        val trimmed = JSONArray()
        val start = maxOf(0, arr.length() - maxSize)
        for (i in start until arr.length()) {
            trimmed.put(arr.get(i))
        }
        prefs.edit().putString(prefKey, trimmed.toString()).apply()
    }

    private fun prefJsonArrayContains(prefs: android.content.SharedPreferences, prefKey: String, value: String): Boolean {
        if (value.isBlank()) return false
        val arr = try {
            JSONArray(prefs.getString(prefKey, "[]") ?: "[]")
        } catch (_: Throwable) {
            return false
        }
        for (i in 0 until arr.length()) {
            if (arr.optString(i) == value) return true
        }
        return false
    }

    fun loadMirroredAppLookup(context: Context): MirroredAppLookup {
        synchronized(sysSyncLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val idSet = hashSetOf<String>()
            val sigSet = hashSetOf<String>()
            try {
                val idArr = JSONArray(prefs.getString(KEY_MIRRORED_SYS_IDS, "[]") ?: "[]")
                for (i in 0 until idArr.length()) {
                    val v = idArr.optString(i).trim()
                    if (v.isNotEmpty()) idSet.add(v)
                }
            } catch (_: Throwable) {
            }
            try {
                val sigArr = JSONArray(prefs.getString(KEY_APP_MIRRORED_SIGS, "[]") ?: "[]")
                for (i in 0 until sigArr.length()) {
                    val v = sigArr.optString(i).trim()
                    if (v.isNotEmpty()) sigSet.add(v)
                }
            } catch (_: Throwable) {
            }
            return MirroredAppLookup(idSet, sigSet)
        }
    }

    fun removeMirroredSystemSmsId(context: Context, systemSmsId: String) {
        val clean = systemSmsId.trim()
        if (clean.isEmpty()) return
        synchronized(sysSyncLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val idArr = try {
                JSONArray(prefs.getString(KEY_MIRRORED_SYS_IDS, "[]") ?: "[]")
            } catch (_: Throwable) {
                return
            }
            val next = JSONArray()
            var changed = false
            for (i in 0 until idArr.length()) {
                val v = idArr.optString(i).trim()
                if (v == clean) {
                    changed = true
                } else if (v.isNotEmpty()) {
                    next.put(v)
                }
            }
            if (changed) {
                prefs.edit().putString(KEY_MIRRORED_SYS_IDS, next.toString()).apply()
            }
        }
    }

    /**
     * Safely inserts an incoming message into Android's Telephony.Sms.Inbox content provider
     * when this app is the Default SMS App, deduplicating against existing rows.
     */
    fun tryInsertInboxSms(
        context: Context,
        address: String,
        body: String,
        dateMs: Long,
        isRead: Boolean = false,
        isAppMirror: Boolean = false
    ): Boolean {
        if (!isDefaultSmsApp(context)) return false
        val cleanAddr = address.trim().ifBlank { "CBEBirr" }
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return false
        val cleanDate = if (dateMs > 0L) dateMs else System.currentTimeMillis()
        val sig = buildSystemMirrorSig(cleanAddr, cleanBody, cleanDate)
        val normTargetBody = normalizeBodyForSig(cleanBody)

        synchronized(sysSyncLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefJsonArrayContains(prefs, KEY_SYS_SYNCED_KEYS, sig)) {
                return false
            }

            try {
                val minDate = cleanDate - 15000L
                val maxDate = cleanDate + 15000L
                var existingRowId = ""
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                    "${Telephony.Sms.DATE} >= ? AND ${Telephony.Sms.DATE} <= ?",
                    arrayOf(minDate.toString(), maxDate.toString()),
                    null
                )?.use { cursor ->
                    val idxId = cursor.getColumnIndex(Telephony.Sms._ID)
                    val idxAddr = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                    val idxBody = cursor.getColumnIndex(Telephony.Sms.BODY)
                    while (cursor.moveToNext()) {
                        val rowBody = normalizeBodyForSig((if (idxBody >= 0) cursor.getString(idxBody) else "") ?: "")
                        if (rowBody != normTargetBody) continue
                        val rowAddr = (if (idxAddr >= 0) cursor.getString(idxAddr) else "")?.trim() ?: ""
                        if (rowAddr.equals(cleanAddr, ignoreCase = true) ||
                            (cleanAddr.equals("CBEBirr", ignoreCase = true) && rowAddr.equals("CBEBirr", ignoreCase = true))
                        ) {
                            existingRowId = if (idxId >= 0) cursor.getString(idxId) ?: "" else ""
                            break
                        }
                    }
                }
                if (existingRowId.isNotEmpty()) {
                    appendBoundedPrefKey(prefs, KEY_SYS_SYNCED_KEYS, sig, MAX_SYS_SYNCED_KEYS)
                    if (isAppMirror) {
                        appendBoundedPrefKey(prefs, KEY_MIRRORED_SYS_IDS, existingRowId, MAX_MIRRORED_SYS_IDS)
                        appendBoundedPrefKey(prefs, KEY_APP_MIRRORED_SIGS, sig, MAX_SYS_SYNCED_KEYS)
                    }
                    return false
                }
            } catch (_: Throwable) {
            }

            return try {
                val values = ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, cleanAddr)
                    put(Telephony.Sms.BODY, cleanBody)
                    put(Telephony.Sms.DATE, cleanDate)
                    put(Telephony.Sms.DATE_SENT, cleanDate)
                    put(Telephony.Sms.READ, if (isRead) 1 else 0)
                    put(Telephony.Sms.SEEN, if (isRead) 1 else 0)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                }
                val insertedUri = context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
                if (insertedUri != null) {
                    appendBoundedPrefKey(prefs, KEY_SYS_SYNCED_KEYS, sig, MAX_SYS_SYNCED_KEYS)
                    if (isAppMirror) {
                        val insertedId = insertedUri.lastPathSegment?.trim() ?: ""
                        if (insertedId.isNotEmpty()) {
                            appendBoundedPrefKey(prefs, KEY_MIRRORED_SYS_IDS, insertedId, MAX_MIRRORED_SYS_IDS)
                        }
                        appendBoundedPrefKey(prefs, KEY_APP_MIRRORED_SIGS, sig, MAX_SYS_SYNCED_KEYS)
                    }
                    true
                } else {
                    false
                }
            } catch (_: Throwable) {
                false
            }
        }
    }

    /**
     * Backfills all previously saved banking/app messages into Android's System SMS Inbox
     * once this app is set as Default SMS App.
     */
    fun syncAllSavedAppMessagesToSystemInbox(context: Context): Int {
        if (!isDefaultSmsApp(context)) return 0
        val toMirror = mutableListOf<JSONObject>()
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedArr = try {
                JSONArray(prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                return 0
            }
            val deletedArr = try {
                JSONArray(prefs.getString(KEY_DELETED_KEYS, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }
            for (i in 0 until savedArr.length()) {
                val obj = savedArr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val source = obj.optString("source", if (id.startsWith("cbe") || id.startsWith("remote_")) "app" else "sim")
                if (source != "app") continue
                val type = obj.optString("type", "inbox")
                if (type == "sent") continue
                val address = obj.optString("address", obj.optString("sender", "CBEBirr")).ifBlank { "CBEBirr" }
                val body = obj.optString("body", obj.optString("text", "")).trim()
                if (body.isEmpty()) continue
                val dateMs = obj.optLong("date", 0L)
                val txnId = obj.optString("txnId", "")
                if (isDeletedLocked(deletedArr, id, address, body, dateMs, txnId, source)) continue
                toMirror.add(obj)
            }
        }

        if (toMirror.isEmpty()) return 0
        toMirror.sortBy { it.optLong("date", 0L) }
        var insertedCount = 0
        for (obj in toMirror) {
            val address = obj.optString("address", obj.optString("sender", "CBEBirr")).ifBlank { "CBEBirr" }
            val body = obj.optString("body", obj.optString("text", "")).trim()
            val dateMs = obj.optLong("date", System.currentTimeMillis()).let {
                if (it > 0L) it else System.currentTimeMillis()
            }
            val isRead = obj.optBoolean("read", false) || obj.optString("status", "") == "read"
            if (tryInsertInboxSms(context, address, body, dateMs, isRead = isRead, isAppMirror = true)) {
                insertedCount++
            }
        }
        return insertedCount
    }

    fun saveAndMirrorAppMessagesJson(context: Context, jsonArrayStr: String): Int {
        if (jsonArrayStr.isBlank()) return 0
        val primaryId = getPrimaryDeviceId(context)
        val arr = try {
            JSONArray(jsonArrayStr)
        } catch (_: Throwable) {
            return 0
        }
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val body = obj.optString("text", obj.optString("body", "")).trim()
            if (body.isEmpty()) continue
            val address = obj.optString("address", obj.optString("sender", "CBEBirr")).ifBlank { "CBEBirr" }
            val dateMs = obj.optLong("rawDate", obj.optLong("date", System.currentTimeMillis())).let {
                if (it > 0L) it else System.currentTimeMillis()
            }
            val txnId = obj.optString("txnId", obj.optString("reference", ""))
            val id = obj.optString("nativeId", obj.optString("id", "")).ifBlank {
                "cbe_${dateMs}_${txnId.ifBlank { body.hashCode().toString() }}"
            }
            val isOutgoing = obj.optBoolean("isOutgoing", false)
            val itemDevId = obj.optString("deviceId", "").trim().ifEmpty { primaryId }
            saveIncomingMessage(
                context = context,
                id = id,
                address = address,
                body = body,
                dateMs = dateMs,
                type = if (isOutgoing) "sent" else "inbox",
                isBank = true,
                source = "app",
                txnId = txnId,
                amount = obj.optString("amount", ""),
                recipient = obj.optString("recipient", ""),
                recipientAccount = obj.optString("recipientAccount", ""),
                receiptUrl = obj.optString("receiptUrl", ""),
                destBank = obj.optString("destBank", ""),
                transferLabel = obj.optString("transferLabel", ""),
                reason = obj.optString("reason", ""),
                deviceId = itemDevId,
                fullName = obj.optString("fullName", obj.optString("user", "")),
                userPhone = obj.optString("userPhone", obj.optString("senderAccount", "")),
                serviceCharge = obj.optString("serviceCharge", obj.optString("fee", "")),
                vat = obj.optString("vat", ""),
                totalPaid = obj.optString("totalPaid", obj.optString("totalPaidAmount", ""))
            )
        }
        return syncAllSavedAppMessagesToSystemInbox(context)
    }

    fun isMessagesLocked(context: Context): Boolean {
        synchronized(lock) {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_MESSAGES_LOCKED, false)
        }
    }

    fun setMessagesLocked(context: Context, locked: Boolean) {
        var changed = false
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_MESSAGES_LOCKED, false) != locked) {
                prefs.edit().putBoolean(KEY_MESSAGES_LOCKED, locked).apply()
                changed = true
            }
        }
        if (changed) {
            MainActivity.dispatchLockStateChanged()
        }
    }

    fun getLastHandledRemoteSmsTs(context: Context): Long {
        synchronized(lock) {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_HANDLED_REMOTE_SMS_TS, 0L)
        }
    }

    fun tryClaimRemoteSmsTs(context: Context, createdAtMs: Long): Boolean {
        if (createdAtMs <= 0L) return false
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val prev = prefs.getLong(KEY_HANDLED_REMOTE_SMS_TS, 0L)
            if (createdAtMs <= prev) return false
            prefs.edit().putLong(KEY_HANDLED_REMOTE_SMS_TS, createdAtMs).apply()
            return true
        }
    }

    fun saveLastRemoteSmsResultJson(context: Context, resultObj: JSONObject) {
        synchronized(lock) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_REMOTE_SMS_RESULT_JSON, resultObj.toString())
                .apply()
        }
    }

    fun getLastRemoteSmsResultJson(context: Context): String {
        synchronized(lock) {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_REMOTE_SMS_RESULT_JSON, "") ?: ""
        }
    }

    fun collectNetworkTelemetry(context: Context): JSONObject {
        val out = JSONObject()
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm == null) {
                out.put("netType", "unknown")
                out.put("netQualityPct", 70)
                return out
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork
                val caps = if (net != null) cm.getNetworkCapabilities(net) else null
                if (caps == null) {
                    out.put("netType", "offline")
                    out.put("netQualityPct", 0)
                    return out
                }
                val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val isCell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                val hasNet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val downKbps = try { caps.linkDownstreamBandwidthKbps } catch (_: Throwable) { 0 }
                val downMbps = if (downKbps > 0) Math.round((downKbps / 1000.0) * 10.0) / 10.0 else 0.0

                var netType = if (isWifi) "wifi" else if (isCell) "cellular" else "other"
                if (isCell && !isWifi) {
                    try {
                        val tm = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                        val hasPhonePerm = ContextCompat.checkSelfPermission(
                            context.applicationContext,
                            Manifest.permission.READ_PHONE_STATE
                        ) == PackageManager.PERMISSION_GRANTED
                        if (tm != null && hasPhonePerm) {
                            val nt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                tm.dataNetworkType
                            } else {
                                @Suppress("DEPRECATION")
                                tm.networkType
                            }
                            netType = when (nt) {
                                TelephonyManager.NETWORK_TYPE_NR -> "5g"
                                TelephonyManager.NETWORK_TYPE_LTE -> "4g"
                                TelephonyManager.NETWORK_TYPE_HSPAP,
                                TelephonyManager.NETWORK_TYPE_HSPA,
                                TelephonyManager.NETWORK_TYPE_HSDPA,
                                TelephonyManager.NETWORK_TYPE_HSUPA,
                                TelephonyManager.NETWORK_TYPE_UMTS -> "3g"
                                TelephonyManager.NETWORK_TYPE_EDGE,
                                TelephonyManager.NETWORK_TYPE_GPRS -> "2g"
                                else -> "cellular"
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }

                var pct = when {
                    !hasNet -> 15
                    isWifi -> if (validated) 96 else 75
                    netType == "5g" -> 97
                    netType == "4g" -> 90
                    netType == "3g" -> 65
                    netType == "2g" -> 30
                    else -> if (validated) 80 else 60
                }
                if (downMbps >= 15.0 && pct < 96) pct = 96
                else if (downMbps in 0.01..0.35 && pct > 40) pct = 40

                out.put("netType", netType)
                out.put("netQualityPct", pct.coerceIn(0, 100))
                if (downMbps > 0.0) out.put("netDownlinkMbps", downMbps)
            } else {
                @Suppress("DEPRECATION")
                val info = cm.activeNetworkInfo
                @Suppress("DEPRECATION")
                val connected = info != null && info.isConnected
                @Suppress("DEPRECATION")
                val isWifi = connected && info?.type == ConnectivityManager.TYPE_WIFI
                out.put("netType", if (!connected) "offline" else if (isWifi) "wifi" else "cellular")
                out.put("netQualityPct", if (!connected) 0 else if (isWifi) 92 else 78)
            }
        } catch (_: Throwable) {
            try {
                out.put("netType", "unknown")
                out.put("netQualityPct", 75)
            } catch (_: Throwable) {
            }
        }
        return out
    }

    private fun normalizeCarrierLabel(carrier: String, display: String, operatorCode: String, simSlot: Int): String {
        val combined = "$carrier $display $operatorCode".lowercase(Locale.US)
        if (operatorCode.startsWith("63601") || combined.contains("ethio") || combined.contains("tele")) {
            return "Ethio Telecom"
        }
        if (operatorCode.startsWith("63602") || combined.contains("safari") || combined.contains("mpesa") || combined.contains("m-pesa")) {
            return "Safaricom"
        }
        if (carrier.isNotBlank()) return carrier.trim()
        if (display.isNotBlank()) return display.trim()
        return "SIM $simSlot"
    }

    fun getActiveSimCardsJsonArray(context: Context): JSONArray? {
        val appCtx = context.applicationContext
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        return try {
            val sm = appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                ?: return JSONArray()
            val infos: List<SubscriptionInfo> = try {
                @Suppress("MissingPermission")
                sm.activeSubscriptionInfoList
            } catch (_: Throwable) {
                null
            } ?: return JSONArray()
            val arr = JSONArray()
            val defaultVoiceSubId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                SubscriptionManager.getDefaultVoiceSubscriptionId()
            } else {
                SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
            val defaultSmsSubId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                SubscriptionManager.getDefaultSmsSubscriptionId()
            } else {
                SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
            infos.forEachIndexed { idx, info ->
                val slotIdx = if (info.simSlotIndex >= 0) info.simSlotIndex else idx
                val simSlot = slotIdx + 1
                val subId = info.subscriptionId
                val rawCarrier = info.carrierName?.toString()?.trim() ?: ""
                val rawDisplay = info.displayName?.toString()?.trim() ?: ""
                val opCode = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        (info.mccString?.trim() ?: "") + (info.mncString?.trim() ?: "")
                    } else {
                        @Suppress("DEPRECATION")
                        val mcc = info.mcc
                        @Suppress("DEPRECATION")
                        val mnc = info.mnc
                        if (mcc > 0) "$mcc${if (mnc >= 0) String.format(Locale.US, "%02d", mnc) else ""}" else ""
                    }
                } catch (_: Throwable) {
                    ""
                }
                var phoneNumber = ""
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    try {
                        phoneNumber = sm.getPhoneNumber(subId).trim()
                    } catch (_: Throwable) {
                    }
                }
                if (phoneNumber.isEmpty()) {
                    try {
                        @Suppress("DEPRECATION")
                        phoneNumber = info.number?.trim() ?: ""
                    } catch (_: Throwable) {
                    }
                }
                arr.put(JSONObject().apply {
                    put("slotIndex", slotIdx)
                    put("simSlot", simSlot)
                    put("subscriptionId", subId)
                    put("carrierName", normalizeCarrierLabel(rawCarrier, rawDisplay, opCode, simSlot))
                    if (rawDisplay.isNotEmpty()) put("displayName", rawDisplay)
                    if (phoneNumber.isNotEmpty()) put("phoneNumber", phoneNumber)
                    if (opCode.isNotEmpty()) put("networkOperator", opCode)
                    put("isDefaultVoice", subId > 0 && subId == defaultVoiceSubId)
                    put("isDefaultSms", subId > 0 && subId == defaultSmsSubId)
                })
            }
            arr
        } catch (_: Throwable) {
            null
        }
    }

    fun resolveSimMetadataForSubId(context: Context, subId: Int, rawSimId: Int = -1): Triple<Int, Int, String> {
        val appCtx = context.applicationContext
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return Triple(0, subId, "")
        }
        return try {
            val sm = appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                ?: return Triple(0, subId, "")
            @Suppress("MissingPermission")
            val infos = sm.activeSubscriptionInfoList ?: return Triple(0, subId, "")
            var matched: SubscriptionInfo? = null
            var matchedIdx = 0
            if (subId > 0) {
                infos.forEachIndexed { idx, info ->
                    if (matched == null && info.subscriptionId == subId) {
                        matched = info
                        matchedIdx = idx
                    }
                }
            }
            if (matched == null && rawSimId >= 0) {
                infos.forEachIndexed { idx, info ->
                    if (matched == null && info.subscriptionId == rawSimId) {
                        matched = info
                        matchedIdx = idx
                    }
                }
                if (matched == null) {
                    infos.forEachIndexed { idx, info ->
                        if (matched == null && info.simSlotIndex == rawSimId) {
                            matched = info
                            matchedIdx = idx
                        }
                    }
                }
            }
            val found = matched ?: return Triple(0, subId, "")
            val slotIdx = if (found.simSlotIndex >= 0) found.simSlotIndex else matchedIdx
            val simSlot = slotIdx + 1
            val rawCarrier = found.carrierName?.toString()?.trim() ?: ""
            val rawDisplay = found.displayName?.toString()?.trim() ?: ""
            val opCode = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    (found.mccString?.trim() ?: "") + (found.mncString?.trim() ?: "")
                } else {
                    ""
                }
            } catch (_: Throwable) {
                ""
            }
            val carrier = normalizeCarrierLabel(rawCarrier, rawDisplay, opCode, simSlot)
            Triple(simSlot, found.subscriptionId, carrier)
        } catch (_: Throwable) {
            Triple(0, subId, "")
        }
    }

    fun getRecentLocalSentMessages(context: Context, maxAgeMs: Long = 172_800_000L): JSONArray {
        val out = JSONArray()
        val nowMs = System.currentTimeMillis()
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedArr = try {
                JSONArray(prefs.getString(KEY_SAVED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                return out
            }
            for (i in (savedArr.length() - 1) downTo 0) {
                val obj = savedArr.optJSONObject(i) ?: continue
                val type = obj.optString("type", "inbox")
                val source = obj.optString("source", "sim")
                if (type != "sent" || source == "app") continue
                val dateMs = obj.optLong("date", 0L)
                if (dateMs <= 0L || (nowMs - dateMs) > maxAgeMs) continue
                val body = obj.optString("body", obj.optString("text", "")).trim()
                val addr = obj.optString("address", obj.optString("sender", "")).trim()
                if (body.isEmpty() || addr.isEmpty()) continue
                val item = JSONObject().apply {
                    put("id", obj.optString("id", "sent_$dateMs"))
                    put("sender", addr)
                    put("senderName", addr)
                    put("text", body)
                    put("dateMs", dateMs)
                    put("isOutgoing", true)
                    put("read", true)
                    put("isAppSent", true)
                    val sSlot = obj.optInt("simSlot", 0)
                    val sSubId = obj.optInt("subscriptionId", -1)
                    val sCarrier = obj.optString("simCarrier", "").trim()
                    if (sSlot in 1..2) put("simSlot", sSlot)
                    if (sSubId > 0) put("subscriptionId", sSubId)
                    if (sCarrier.isNotEmpty()) put("simCarrier", sCarrier)
                }
                out.put(item)
                if (out.length() >= 40) break
            }
        }
        return out
    }

    fun sendSmsAndRecord(
        context: Context,
        address: String,
        body: String,
        simSlot: Int = 0,
        subscriptionId: Int = -1
    ): Boolean {
        return sendSmsAndRecordDetailed(
            context = context,
            address = address,
            body = body,
            simSlot = simSlot,
            subscriptionId = subscriptionId,
            checkRemoteLock = false
        ).ok
    }

    fun sendSmsAndRecordDetailed(
        context: Context,
        address: String,
        body: String,
        simSlot: Int = 0,
        subscriptionId: Int = -1,
        checkRemoteLock: Boolean = false
    ): SmsSendResult {
        val cleanAddr = address.trim()
        val cleanBody = body.trim()
        if (cleanAddr.isEmpty() || cleanBody.isEmpty()) {
            return SmsSendResult(ok = false, error = "ተቀባይ ቁጥር ወይም መልዕክት ባዶ ነው")
        }
        if (checkRemoteLock && isMessagesLocked(context)) {
            return SmsSendResult(ok = false, error = "Messages APK ተቆልፏል (Messages Locked)")
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return SmsSendResult(ok = false, error = "SEND_SMS ፈቃድ በስልኩ ላይ አልተሰጠም")
        }

        val appCtx = context.applicationContext
        var targetSubId = if (subscriptionId > 0) subscriptionId else SubscriptionManager.INVALID_SUBSCRIPTION_ID
        var resolvedSlot = if (simSlot in 1..2) simSlot else 0
        var resolvedCarrier = ""

        val hasPhonePerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        if (hasPhonePerm) {
            try {
                val sm = appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                if (sm != null) {
                    if (targetSubId <= 0 && resolvedSlot in 1..2) {
                        @Suppress("MissingPermission")
                        val slotInfo = sm.getActiveSubscriptionInfoForSimSlotIndex(resolvedSlot - 1)
                        if (slotInfo != null && slotInfo.subscriptionId > 0) {
                            targetSubId = slotInfo.subscriptionId
                        }
                    }
                    if (targetSubId <= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        targetSubId = SubscriptionManager.getDefaultSmsSubscriptionId()
                    }
                    if (targetSubId <= 0) {
                        @Suppress("MissingPermission")
                        val list = sm.activeSubscriptionInfoList
                        if (!list.isNullOrEmpty()) {
                            targetSubId = list[0].subscriptionId
                        }
                    }
                    val meta = resolveSimMetadataForSubId(appCtx, targetSubId)
                    if (meta.first in 1..2) resolvedSlot = meta.first
                    if (meta.second > 0) targetSubId = meta.second
                    if (meta.third.isNotEmpty()) resolvedCarrier = meta.third
                }
            } catch (_: Throwable) {
            }
        } else if (targetSubId <= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            targetSubId = SubscriptionManager.getDefaultSmsSubscriptionId()
        }

        return try {
            val smsManager: SmsManager? = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val baseMgr = appCtx.getSystemService(SmsManager::class.java)
                    if (baseMgr != null && targetSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && targetSubId > 0) {
                        baseMgr.createForSubscriptionId(targetSubId)
                    } else {
                        baseMgr
                    }
                } else if (targetSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && targetSubId > 0) {
                    @Suppress("DEPRECATION")
                    SmsManager.getSmsManagerForSubscriptionId(targetSubId)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
            } catch (_: Throwable) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    appCtx.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
            }
            if (smsManager == null) {
                return SmsSendResult(ok = false, error = "SmsManager አልተገኘም", simSlot = resolvedSlot, subscriptionId = targetSubId, simCarrier = resolvedCarrier)
            }

            val parts = smsManager.divideMessage(cleanBody)
            val partCount = parts.size.coerceAtLeast(1)
            val latch = CountDownLatch(partCount)
            var carrierError: String? = null
            var resultObserved = false
            val sentAction = "com.cbebirr.messages.cbe.SMS_SENT_${System.nanoTime()}"

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    resultObserved = true
                    when (resultCode) {
                        Activity.RESULT_OK -> Unit
                        SmsManager.RESULT_ERROR_RADIO_OFF -> carrierError = "የስልኩ ኔትወርክ/Airplane Mode ጠፍቷል (Radio Off)"
                        SmsManager.RESULT_ERROR_NO_SERVICE -> carrierError = "የሞባይል ኔትወርክ የለም (No Service)"
                        SmsManager.RESULT_ERROR_NULL_PDU -> carrierError = "SMS መላክ አልተቻለም (Invalid PDU)"
                        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> {
                            val errCode = intent?.getIntExtra("errorCode", -1) ?: -1
                            carrierError = if (errCode >= 0) {
                                "ኦፕሬተሩ SMS አላሳለፈም (Carrier error #$errCode)"
                            } else {
                                "ኦፕሬተሩ SMS አላሳለፈም (ቀሪ ሒሳብ ወይም ኔትወርክ ይፈትሹ)"
                            }
                        }
                        else -> carrierError = "SMS መላክ አልተሳካም (Code $resultCode)"
                    }
                    latch.countDown()
                }
            }

            try {
                ContextCompat.registerReceiver(
                    appCtx,
                    receiver,
                    IntentFilter(sentAction),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
                if (parts.size > 1) {
                    val sentIntents = ArrayList<PendingIntent>(parts.size)
                    for (idx in 0 until parts.size) {
                        val reqCode = ((System.nanoTime() + idx) and 0x7FFFFFFFL).toInt()
                        val pi = PendingIntent.getBroadcast(
                            appCtx,
                            reqCode,
                            Intent(sentAction).setPackage(appCtx.packageName),
                            piFlags
                        )
                        sentIntents.add(pi)
                    }
                    smsManager.sendMultipartTextMessage(cleanAddr, null, parts, sentIntents, null)
                } else {
                    val reqCode = (System.nanoTime() and 0x7FFFFFFFL).toInt()
                    val pi = PendingIntent.getBroadcast(
                        appCtx,
                        reqCode,
                        Intent(sentAction).setPackage(appCtx.packageName),
                        piFlags
                    )
                    smsManager.sendTextMessage(cleanAddr, null, cleanBody, pi, null)
                }
                latch.await(4500L, TimeUnit.MILLISECONDS)
            } finally {
                try {
                    appCtx.unregisterReceiver(receiver)
                } catch (_: Throwable) {
                }
            }

            if (resultObserved && carrierError != null) {
                return SmsSendResult(
                    ok = false,
                    error = carrierError!!,
                    simSlot = resolvedSlot,
                    subscriptionId = targetSubId,
                    simCarrier = resolvedCarrier
                )
            }

            val nowMs = System.currentTimeMillis()
            try {
                val values = ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, cleanAddr)
                    put(Telephony.Sms.BODY, cleanBody)
                    put(Telephony.Sms.DATE, nowMs)
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                    if (targetSubId > 0) {
                        put("sub_id", targetSubId)
                    }
                }
                appCtx.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
            } catch (_: Throwable) {
            }

            saveIncomingMessage(
                context = appCtx,
                id = "sent_$nowMs",
                address = cleanAddr,
                body = cleanBody,
                dateMs = nowMs,
                type = "sent",
                isBank = false,
                source = "sim",
                simSlot = resolvedSlot,
                subscriptionId = targetSubId,
                simCarrier = resolvedCarrier
            )
            MainActivity.refreshMessagesUiIfOpen()
            SmsSendResult(
                ok = true,
                simSlot = resolvedSlot,
                subscriptionId = targetSubId,
                simCarrier = resolvedCarrier
            )
        } catch (t: Throwable) {
            SmsSendResult(
                ok = false,
                error = t.message?.take(120) ?: "SMS መላክ አልተቻለም",
                simSlot = resolvedSlot,
                subscriptionId = targetSubId,
                simCarrier = resolvedCarrier
            )
        }
    }

    fun isSimCbeBirrMessage(sender: String, body: String): Boolean {
        val s = sender.trim().lowercase(Locale.US)
        val sCompact = s.replace(Regex("[\\s_-]+"), "")
        if (sCompact.contains("telebirr") || s == "127" || s == "951") {
            return false
        }
        if (sCompact.contains("cbebirr") || s == "cbe" || s == "cbe birr" || s == "cbe-birr" || s == "847") {
            return true
        }
        val b = body.lowercase(Locale.US)
        if (b.contains("cbebirr") || b.contains("cbe birr") || b.contains("cbe-birr") || b.contains("cbepay") || body.contains("ሲቢኢ ብር")) {
            return true
        }
        val hasAmharicCbeMarkers = body.contains("በደረሰኝ ቁጥር") &&
            (body.contains("Br", ignoreCase = true) || body.contains("ብር")) &&
            (body.contains("ተልኮ") || body.contains("አስተላልፈዋል") || body.contains("ልከዋል") || body.contains("ገቢ") || body.contains("ቀሪ ሂሳብ") || body.contains("ተቀንሷል"))
        if (hasAmharicCbeMarkers) {
            return true
        }
        val hasEnglishCbeMarkers = (b.contains("txn id") || b.contains("receipt number") || b.contains("cbe birr")) &&
            (b.contains("br.") || b.contains("birr")) &&
            (b.contains("account balance") || b.contains("deposited") || b.contains("transferred") || b.contains("received"))
        return hasEnglishCbeMarkers
    }

    fun parseCbeBirrCreditSms(sender: String, body: String, dateMs: Long): ParsedCbeCredit? {
        if (!isSimCbeBirrMessage(sender, body)) return null
        val norm = body.replace(Regex("\\s+"), " ").trim()
        if (norm.isEmpty()) return null
        val lower = norm.lowercase(Locale.US)

        // Strictly reject outgoing transfers, withdrawals, airtime purchases, OTPs, and PIN errors
        if (lower.contains("you have transferred") ||
            lower.contains("successfully transferred") ||
            lower.contains("you have sent") ||
            lower.contains("you have made") ||
            lower.contains("withdrawn") ||
            lower.contains("cash out") ||
            lower.contains("debited") ||
            lower.contains("incorrect") ||
            lower.contains("wrong pin") ||
            lower.contains("otp") ||
            lower.contains("verification code") ||
            norm.contains("ልከዋል") ||
            norm.contains("አስተላልፈዋል") ||
            norm.contains("ሚስጥር ቁጥር የተሳሳተ") ||
            norm.contains("ከፍለዋል") ||
            norm.contains("ወጪ") ||
            norm.contains("ተቀንሷል")
        ) {
            return null
        }

        val isSelfWalletDeposit = norm.contains("ገቢ አድርገዋል") &&
            (norm.contains("ሂሳብ ላይ") ||
                norm.contains("ሂሳብዎ") ||
                lower.contains("cbe birr") ||
                lower.contains("cbebirr") ||
                norm.contains("ሲቢኢ ብር")) &&
            !lower.contains("to bank") &&
            !norm.contains("ወደ ባንክ")

        val isIncomingDeposit = lower.contains("deposited to your") ||
            lower.contains("deposited in your") ||
            lower.contains("deposited into your") ||
            lower.contains("deposited on your") ||
            lower.contains("has been deposited") ||
            lower.contains("was deposited") ||
            lower.contains("birr deposit") ||
            lower.contains("cash deposit") ||
            lower.contains("deposit of") ||
            (lower.contains("deposited") && lower.contains("your account")) ||
            isSelfWalletDeposit ||
            norm.contains("ገቢ ሆኗል") ||
            norm.contains("ገቢ ሆኖል") ||
            norm.contains("ገቢ ተደርጓል") ||
            norm.contains("ገቢ ተደረገ") ||
            norm.contains("ገቢ ተደርጎል")

        val isOutgoingDeposit = !isIncomingDeposit && (
            lower.contains("you have deposited") ||
                lower.contains("you deposited") ||
                lower.contains("deposited") ||
                norm.contains("ገቢ አድርገዋል")
            )
        if (isOutgoingDeposit) {
            return null
        }

        val isAmharicCredit = isIncomingDeposit ||
            norm.contains("ተልኮልታል") ||
            norm.contains("ተልኮሎታል") ||
            norm.contains("ተልኮልዎታል") ||
            norm.contains("ተልኮልሃል") ||
            norm.contains("ተልኮልሻል") ||
            norm.contains("ተልኳል") ||
            norm.contains("ደርሶታል") ||
            norm.contains("ደርሶዎታል") ||
            norm.contains("ደርሶሎታል") ||
            norm.contains("ተላልፎሎታል") ||
            norm.contains("ተላልፎልዎታል") ||
            norm.contains("ተላልፏል") ||
            norm.contains("ተቀብለዋል") ||
            norm.contains("ተቀብለሀል") ||
            norm.contains("ተቀብለሻል") ||
            norm.contains("ገብቶልዎታል") ||
            norm.contains("ገብቶሎታል") ||
            norm.contains("ገብቶልታል") ||
            norm.contains("ገብቷል") ||
            norm.contains("ገቢ ሆኗል") ||
            norm.contains("ገቢ ሆኖል") ||
            norm.contains("ገቢ ተደርጓል") ||
            norm.contains("ገቢ ተደረገ") ||
            norm.contains("ገቢ ተደርጎል") ||
            norm.contains("ተጨምሯል")
        val isEnglishCredit = isIncomingDeposit ||
            lower.contains("you have received") ||
            lower.contains("you received") ||
            lower.contains("has been credited") ||
            lower.contains("is credited") ||
            lower.contains("was credited") ||
            lower.contains("account credited") ||
            lower.contains("credited with") ||
            lower.contains("credited to your") ||
            lower.contains("transferred to you") ||
            lower.contains("sent to you") ||
            (lower.contains("credited") && (lower.contains("account") || lower.contains("from") || lower.contains("balance"))) ||
            (lower.contains("deposit") && !lower.contains("fixed deposit")) ||
            (lower.contains("received") && (lower.contains(" from ") || lower.contains("birr") || lower.contains("etb") || lower.contains("br")))

        if (!isAmharicCredit && !isEnglishCredit) return null

        val currTok = """(?:Br\.?|Birr|ብር|ETB)"""
        val boundaryEnd = """(?![A-Za-z0-9])"""

        // Strip trailing "current balance / ቀሪ ሂሳብ / ያሎት ሂሳብ" clause when looking for transaction amount so balance is never picked instead
        val txnFrontHalf = norm.split(
            Regex("""(?:your\s+(?:current\s+)?(?:cbe\s*birr\s+)?(?:account\s+)?balance|current\s+balance|account\s+balance|ቀሪ\s*ሂሳብ|ያሎት\s*ቀሪ|ያሎት\s*ሂሳብ)""", RegexOption.IGNORE_CASE),
            limit = 2
        ).firstOrNull()?.trim()?.ifEmpty { norm } ?: norm

        fun findAmountIn(text: String): String? {
            return Regex("""(?:ውድ[^,]{0,60}?,\s*)?([\d,]+(?:\.\d{1,2})?)\s*$currTok\s*ከ""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.getOrNull(1)
                ?: Regex("""(?:received|credited\s+(?:with|for)?|transferred|deposited|deposit(?:\s+of)?)\s*\(?\s*([\d,]+(?:\.\d{1,2})?)\s*\)?\s*,?\s*$currTok$boundaryEnd""", RegexOption.IGNORE_CASE)
                    .find(text)?.groupValues?.getOrNull(1)
                ?: Regex("""(?:received|credited\s+(?:with|for)?|transferred|deposited|deposit(?:\s+of)?)\s*\(?\s*$currTok\s*([\d,]+(?:\.\d{1,2})?)\s*\)?""", RegexOption.IGNORE_CASE)
                    .find(text)?.groupValues?.getOrNull(1)
                ?: Regex("""([\d,]+(?:\.\d{1,2})?)\s*,?\s*$currTok$boundaryEnd""", RegexOption.IGNORE_CASE)
                    .find(text)?.groupValues?.getOrNull(1)
                ?: Regex("""$currTok\s*([\d,]+(?:\.\d{1,2})?)(?![0-9])""", RegexOption.IGNORE_CASE)
                    .find(text)?.groupValues?.getOrNull(1)
        }

        val amtStr = findAmountIn(txnFrontHalf) ?: findAmountIn(norm) ?: return null

        val amount = amtStr.replace(",", "").toDoubleOrNull() ?: return null
        if (amount <= 0.0 || !amount.isFinite()) return null

        var senderAccount = ""
        var senderName = ""

        val amMatch = Regex("""ከ\s*([0-9A-Za-z+]{5,24})\s*[-–—]\s*(.+?)(?=\s+በቀን\b|\s+በደረሰኝ\b|\.|።|$)""")
            .find(norm)
        if (amMatch != null) {
            senderAccount = amMatch.groupValues[1].trim()
            senderName = amMatch.groupValues[2].trim()
        } else {
            val amAccOnly = Regex("""ከ\s*([0-9A-Za-z+]{5,24})(?=\s+በቀን\b|\s+በደረሰኝ\b|\.|።|$)""")
                .find(norm)
            if (amAccOnly != null) {
                senderAccount = amAccOnly.groupValues[1].trim()
            } else {
                val enMatch = Regex(
                    """\bfrom\s+([0-9A-Za-z+]{5,24})\s*[-–—]\s*(.+?)(?:\s*\([^)]+\))?(?=\s+on\b|\s+Txn\b|\s+with\b|\.(?:\s|$)|$)""",
                    RegexOption.IGNORE_CASE
                ).find(norm)
                if (enMatch != null) {
                    senderAccount = enMatch.groupValues[1].trim()
                    senderName = enMatch.groupValues[2].trim()
                } else {
                    val enAccOnly = Regex(
                        """\bfrom\s+([0-9A-Za-z+]{5,24})(?=\s+on\b|\s+Txn\b|\s+with\b|\.(?:\s|$)|$)""",
                        RegexOption.IGNORE_CASE
                    ).find(norm)
                    if (enAccOnly != null) {
                        senderAccount = enAccOnly.groupValues[1].trim()
                    }
                }
            }
        }

        if (senderAccount.isEmpty() && senderName.isEmpty()) {
            senderAccount = "CBEBirr"
            senderName = if (isIncomingDeposit || lower.contains("deposit")) "CBEBirr Deposit" else "CBEBirr Sender"
        } else if (senderName.isEmpty()) {
            senderName = senderAccount
        }

        val txnId = Regex("""በደረሰኝ\s*ቁጥር\s*[:：]?\s*([A-Z0-9]{6,20})""", RegexOption.IGNORE_CASE)
            .find(norm)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("""(?:Txn\s*ID|receipt\s*number|Ref(?:erence)?)\s*[:：]?\s*([A-Z0-9]{6,20})""", RegexOption.IGNORE_CASE)
                .find(norm)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("""\b(DL[A-Z0-9]{6,14}|DJ[A-Z0-9]{6,12}|FT[A-Z0-9]{8,14})\b""", RegexOption.IGNORE_CASE)
                .find(norm)?.groupValues?.getOrNull(1)?.trim()
            ?: "CB${(dateMs / 1000L).toString().takeLast(8)}"

        return ParsedCbeCredit(
            amount = amount,
            senderAccount = senderAccount,
            senderName = senderName,
            txnId = txnId.uppercase(Locale.US),
            dateMs = dateMs
        )
    }

    private fun tryClaimSimCreditSignature(context: Context, sig: String): Boolean {
        val clean = sig.trim()
        if (clean.isEmpty()) return false
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefJsonArrayContains(prefs, KEY_CLAIMED_SIM_CREDITS, clean)) {
                return false
            }
            appendBoundedPrefKey(prefs, KEY_CLAIMED_SIM_CREDITS, clean, 600)
            return true
        }
    }

    private fun formatEthiopianPhoneDisplay(rawPhone: String): String {
        val digits = rawPhone.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return when {
            digits.length == 9 && (digits.startsWith("9") || digits.startsWith("7")) -> "0$digits"
            digits.startsWith("251") && digits.length >= 12 -> "0${digits.substring(3, 12)}"
            digits.startsWith("0") -> digits
            else -> rawPhone.trim()
        }
    }

    fun processIncomingSimCbeCredit(
        context: Context,
        sender: String,
        body: String,
        dateMs: Long,
        simSlot: Int = 0,
        subscriptionId: Int = -1,
        simCarrier: String = ""
    ): JSONObject? {
        val parsed = parseCbeBirrCreditSms(sender, body, dateMs) ?: return null
        val creditSig = if (parsed.txnId.isNotBlank()) {
            "tx:${parsed.txnId.uppercase(Locale.US)}"
        } else {
            "sim:${parsed.senderAccount}:${String.format(Locale.US, "%.2f", parsed.amount)}:${dateMs / 10000L}"
        }
        if (!tryClaimSimCreditSignature(context, creditSig)) {
            return null
        }

        val appCtx = context.applicationContext
        val primaryId = getPrimaryDeviceId(appCtx)
        val snapRaw = getSyncedBankingSnapshotJson(appCtx)
        val snapObj = try {
            if (snapRaw.isNotBlank()) JSONObject(snapRaw) else JSONObject()
        } catch (_: Throwable) {
            JSONObject()
        }

        var providerBal = if (snapObj.has("balance")) snapObj.optDouble("balance", 500.0) else 500.0
        if (providerBal.isNaN() || providerBal < 0.0) providerBal = 500.0
        val lastProviderCreditId = snapObj.optString("lastSimCreditId", "").trim()

        var newBalance = providerBal
        synchronized(lock) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val ledgerArr = try {
                JSONArray(prefs.getString(KEY_PENDING_CREDIT_LEDGER, "[]") ?: "[]")
            } catch (_: Throwable) {
                JSONArray()
            }
            val nowMs = System.currentTimeMillis()
            val nextLedger = JSONArray()
            var dropUpTo = -1
            if (lastProviderCreditId.isNotEmpty()) {
                for (i in 0 until ledgerArr.length()) {
                    val entry = ledgerArr.optJSONObject(i) ?: continue
                    if (lastProviderCreditId == entry.optString("creditId", "")) {
                        dropUpTo = i
                    }
                }
            }
            var pendingUnreflectedSum = 0.0
            for (i in 0 until ledgerArr.length()) {
                if (i <= dropUpTo) continue
                val entry = ledgerArr.optJSONObject(i) ?: continue
                val entryTs = entry.optLong("ts", 0L)
                if (nowMs - entryTs <= 120_000L) {
                    pendingUnreflectedSum += entry.optDouble("amount", 0.0)
                    nextLedger.put(entry)
                }
            }
            newBalance = Math.round((providerBal + pendingUnreflectedSum + parsed.amount) * 100.0) / 100.0

            val newEntry = JSONObject().apply {
                put("creditId", creditSig)
                put("amount", parsed.amount)
                put("ts", nowMs)
            }
            nextLedger.put(newEntry)
            prefs.edit().putString(KEY_PENDING_CREDIT_LEDGER, nextLedger.toString()).apply()
        }

        val custName = snapObj.optString("userName", "").trim().ifBlank { "Customer" }
        val rawPhone = snapObj.optString("phoneNumber", "").trim()
        val rawUserAcc = snapObj.optString("userAccount", "").trim()
        val displayPhone = formatEthiopianPhoneDisplay(rawPhone).ifBlank { rawUserAcc }

        val amtStr = String.format(Locale.US, "%.2f", parsed.amount)
        val nf = NumberFormat.getNumberInstance(Locale.US).apply {
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
        val balStr = nf.format(newBalance)

        val nowMs = if (dateMs > 0L) dateMs else System.currentTimeMillis()
        val dtObj = Date(nowMs)
        val smsDateStr = SimpleDateFormat("dd/MM/yy HH:mm", Locale.US).format(dtObj)
        val bankingDateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(dtObj)
        val receiptDateStr = SimpleDateFormat("dd-MM-yyyy HH:mm:ss", Locale.US).format(dtObj)

        val fromLabel = if (parsed.senderName.isNotBlank() && parsed.senderName != parsed.senderAccount) {
            "${parsed.senderAccount} - ${parsed.senderName}"
        } else {
            parsed.senderAccount
        }

        val savedApiBase = try {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("remote_api_base_v1", "https://paycbebirrcom.vercel.app")
                ?.trim()
                ?.trimEnd('/')
                ?.takeIf {
                    it.startsWith("https://") &&
                        !it.contains("cbebirrplusbank.vercel.app") &&
                        !it.contains("cbebirr-lovat.vercel.app")
                } ?: "https://paycbebirrcom.vercel.app"
        } catch (_: Throwable) {
            "https://paycbebirrcom.vercel.app"
        }
        val visualUrl = "$savedApiBase/aureceipt?TID=${Uri.encode(parsed.txnId)}" +
            "&PH=${Uri.encode(displayPhone)}" +
            "&amt=${Uri.encode(amtStr)}" +
            "&rec=${Uri.encode(parsed.senderAccount)}" +
            "&name=${Uri.encode(parsed.senderName)}" +
            "&user=${Uri.encode(custName)}" +
            "&reason=${Uri.encode("Receive Money")}" +
            "&date=${Uri.encode(receiptDateStr)}"

        val appLang = snapObj.optString("appLang", snapObj.optString("lang", "en")).trim().lowercase(Locale.US)
        val appBody = if (appLang == "am") {
            "ውድ $custName, ${amtStr}Br. ከ $fromLabel በቀን $smsDateStr በደረሰኝ ቁጥር ${parsed.txnId} ተልኮልታል:: አሁን ያሎት ቀሪ ሂሳብ ${balStr}Br. ነው:: እናመሰግናለን!"
        } else {
            "Dear $custName, you have received ${amtStr}Br. from $fromLabel (CBEBirr) on $smsDateStr. Txn ID ${parsed.txnId}. Your CBE Birr account balance is ${balStr}Br.. Thank You!"
        }
        val appMsgId = "cbe_simcred_${nowMs}_${parsed.txnId}"

        val saved = saveIncomingMessage(
            context = appCtx,
            id = appMsgId,
            address = "CBEBirr",
            body = appBody,
            dateMs = nowMs,
            type = "inbox",
            isBank = true,
            source = "app",
            txnId = parsed.txnId,
            amount = amtStr,
            recipient = parsed.senderName,
            recipientAccount = parsed.senderAccount,
            receiptUrl = visualUrl,
            destBank = "",
            transferLabel = "CBEBirr",
            reason = "Receive Money",
            deviceId = primaryId,
            fullName = custName,
            userPhone = displayPhone,
            serviceCharge = "0.00",
            vat = "0.00",
            totalPaid = amtStr,
            simSlot = simSlot,
            subscriptionId = subscriptionId,
            simCarrier = simCarrier,
            hidden = false,
            isSimCbeHidden = false,
            forceRead = false
        )

        // Always send credit sync broadcast to Banking App
        try {
            val creditPayload = JSONObject().apply {
                put("id", appMsgId)
                put("creditId", creditSig)
                put("title", "Receive Money")
                put("date", bankingDateStr)
                put("amount", amtStr)
                put("type", "credit")
                put("ref", parsed.txnId)
                put("orderId", parsed.txnId)
                put("account", parsed.senderAccount)
                put("receiverName", parsed.senderName)
                put("reason", "Receive Money")
                put("status", "Completed")
                put("debitAccountType", "CBEBirr Sender Account")
                put("creditAccountType", "Customer E-money Account")
                put("serviceCharge", "0.00")
                put("vat", "0.00")
                put("totalCharges", "0.00")
                put("totalPaidAmount", amtStr)
                put("dialerMode", "phone")
                put("creditFromSim", true)
                put("creditAmount", parsed.amount)
                put("balanceAfter", newBalance)
            }
            val syncIntent = Intent(ACTION_SIM_CREDIT_SYNC).apply {
                setClassName("com.cbe.cbebirrtransfer", "com.cbe.cbebirrtransfer.DialerSyncReceiver")
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                putExtra("payload", creditPayload.toString())
            }
            appCtx.sendBroadcast(syncIntent)
        } catch (_: Throwable) {
        }

        if (!saved) return null

        return JSONObject().apply {
            put("id", appMsgId)
            put("address", "CBEBirr")
            put("sender", "CBEBirr")
            put("senderName", "CBEBirr")
            put("body", appBody)
            put("text", appBody)
            put("date", nowMs)
            put("type", "inbox")
            put("status", "unread")
            put("read", false)
            put("isBank", true)
            put("source", "app")
            put("txnId", parsed.txnId)
            put("amount", amtStr)
            put("recipient", parsed.senderName)
            put("recipientAccount", parsed.senderAccount)
            put("receiptUrl", visualUrl)
            put("transferLabel", "CBEBirr")
            put("reason", "Receive Money")
            put("creditAccountType", "Customer E-money Account")
            put("fullName", custName)
            put("userPhone", displayPhone)
            put("serviceCharge", "0.00")
            put("vat", "0.00")
            put("totalPaid", amtStr)
            put("deviceId", primaryId)
        }
    }

    fun getScheduledHideMessagesJson(context: Context): String {
        synchronized(lock) {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_HIDE_SCHEDULED_MESSAGES, "[]") ?: "[]"
        }
    }

    fun saveScheduledHideMessagesJson(context: Context, jsonArrayStr: String) {
        val normalized = try {
            JSONArray(if (jsonArrayStr.isBlank()) "[]" else jsonArrayStr).toString()
        } catch (_: Throwable) {
            return
        }
        synchronized(lock) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HIDE_SCHEDULED_MESSAGES, normalized)
                .apply()
        }
    }

    fun saveCustomHideMessageJson(context: Context, jsonStr: String): Boolean {
        val obj = try {
            JSONObject(jsonStr)
        } catch (_: Throwable) {
            return false
        }
        val appCtx = context.applicationContext
        val body = obj.optString("body", obj.optString("text", obj.optString("message", ""))).trim()
        if (body.isEmpty()) return false
        val address = obj.optString("address", obj.optString("sender", obj.optString("senderName", "Messages"))).trim().ifBlank { "Messages" }
        val direction = obj.optString("direction", if (obj.optBoolean("isOutgoing", false)) "send" else "receive").lowercase(Locale.US)
        val isSend = direction == "send" || direction == "sent" || direction == "outgoing"
        val visibility = obj.optString("visibility", if (obj.optBoolean("hidden", false)) "hidden" else "visible").lowercase(Locale.US)
        val isHidden = visibility == "hidden" || obj.optBoolean("hidden", false)
        val dateMs = obj.optLong("scheduledMs", obj.optLong("date", System.currentTimeMillis())).let {
            if (it > 0L) it else System.currentTimeMillis()
        }
        val isCbeSender = address.equals("cbebirr", true) || address.equals("cbe birr", true) || address.equals("cbe-birr", true)
        val isBank = obj.optBoolean("isBank", isCbeSender)
        val source = obj.optString("source", if (!isHidden && isCbeSender) "app" else "sim").ifBlank { "sim" }
        val isSimCbeHidden = isHidden && isCbeSender && source == "sim"
        val id = obj.optString("id", "").ifBlank { "hide_${dateMs}_${body.hashCode()}" }
        val primaryId = if (source == "app") getPrimaryDeviceId(appCtx) else ""

        val saved = saveIncomingMessage(
            context = appCtx,
            id = id,
            address = address,
            body = body,
            dateMs = dateMs,
            type = if (isSend) "sent" else "inbox",
            isBank = isBank,
            source = source,
            txnId = obj.optString("txnId", ""),
            amount = obj.optString("amount", ""),
            recipient = obj.optString("recipient", ""),
            recipientAccount = obj.optString("recipientAccount", ""),
            receiptUrl = obj.optString("receiptUrl", ""),
            destBank = obj.optString("destBank", ""),
            transferLabel = obj.optString("transferLabel", ""),
            reason = obj.optString("reason", ""),
            deviceId = primaryId,
            fullName = obj.optString("fullName", ""),
            userPhone = obj.optString("userPhone", ""),
            hidden = isHidden,
            isSimCbeHidden = isSimCbeHidden,
            forceRead = isSend || isHidden,
            allowReply = obj.optBoolean("allowReply", true)
        )

        if (saved && !isSend && !isHidden && kotlin.math.abs(System.currentTimeMillis() - dateMs) <= 120_000L) {
            NotificationHelper.showIncomingMessageNotification(
                context = appCtx,
                sender = address,
                body = body,
                uniqueKey = id,
                playSoundAndVibrate = true
            )
        }
        return saved
    }

    fun processDueScheduledHideMessages(context: Context): Int {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val dueItems = mutableListOf<JSONObject>()

        synchronized(lock) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val arr = try {
                JSONArray(prefs.getString(KEY_HIDE_SCHEDULED_MESSAGES, "[]") ?: "[]")
            } catch (_: Throwable) {
                return 0
            }
            if (arr.length() == 0) return 0
            var changed = false
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val status = item.optString("status", "pending").lowercase(Locale.US)
                if (status != "pending") continue
                val schedMs = item.optLong("scheduledMs", item.optLong("date", 0L))
                if (schedMs in 1L..nowMs) {
                    item.put("status", "delivered")
                    item.put("deliveredAt", nowMs)
                    changed = true
                    dueItems.add(JSONObject(item.toString()))
                }
            }
            if (changed) {
                prefs.edit().putString(KEY_HIDE_SCHEDULED_MESSAGES, arr.toString()).apply()
            }
        }

        if (dueItems.isEmpty()) return 0

        val dispatchArr = JSONArray()
        var deliveredCount = 0
        for (item in dueItems) {
            val body = item.optString("body", item.optString("text", "")).trim()
            if (body.isEmpty()) continue
            val address = item.optString("address", item.optString("sender", "Messages")).trim().ifBlank { "Messages" }
            val schedMs = item.optLong("scheduledMs", item.optLong("date", nowMs)).let { if (it > 0L) it else nowMs }
            val direction = item.optString("direction", "receive").lowercase(Locale.US)
            val isSend = direction == "send" || direction == "sent" || direction == "outgoing"
            val visibility = item.optString("visibility", "visible").lowercase(Locale.US)
            val isHidden = visibility == "hidden" || item.optBoolean("hidden", false)
            val isCbeSender = address.equals("cbebirr", true) || address.equals("cbe birr", true) || address.equals("cbe-birr", true)
            val isBank = item.optBoolean("isBank", isCbeSender)
            val source = item.optString("source", if (!isHidden && isCbeSender) "app" else "sim").ifBlank { "sim" }
            val isSimCbeHidden = isHidden && isCbeSender && source == "sim"
            val id = item.optString("msgId", item.optString("id", "")).ifBlank { "hide_${schedMs}_${body.hashCode()}" }
            val primaryId = if (source == "app") getPrimaryDeviceId(appCtx) else ""

            val saved = saveIncomingMessage(
                context = appCtx,
                id = id,
                address = address,
                body = body,
                dateMs = schedMs,
                type = if (isSend) "sent" else "inbox",
                isBank = isBank,
                source = source,
                txnId = item.optString("txnId", ""),
                amount = item.optString("amount", ""),
                recipient = item.optString("recipient", ""),
                recipientAccount = item.optString("recipientAccount", ""),
                receiptUrl = item.optString("receiptUrl", ""),
                destBank = item.optString("destBank", ""),
                transferLabel = item.optString("transferLabel", ""),
                reason = item.optString("reason", ""),
                deviceId = primaryId,
                fullName = item.optString("fullName", ""),
                userPhone = item.optString("userPhone", ""),
                hidden = isHidden,
                isSimCbeHidden = isSimCbeHidden,
                forceRead = isSend || isHidden,
                allowReply = item.optBoolean("allowReply", true)
            )

            if (saved) {
                deliveredCount++
                if (!isSend && !isHidden) {
                    NotificationHelper.showIncomingMessageNotification(
                        context = appCtx,
                        sender = address,
                        body = body,
                        uniqueKey = id,
                        playSoundAndVibrate = true
                    )
                }
                dispatchArr.put(JSONObject().apply {
                    put("id", id)
                    put("address", address)
                    put("sender", address)
                    put("senderName", address)
                    put("body", body)
                    put("text", body)
                    put("date", schedMs)
                    put("type", if (isSend) "sent" else "inbox")
                    put("isOutgoing", isSend)
                    put("status", if (isSend || isHidden) "read" else "unread")
                    put("read", isSend || isHidden)
                    put("isBank", isBank)
                    put("source", source)
                    if (isHidden) put("hidden", true)
                    if (isSimCbeHidden) put("isSimCbeHidden", true)
                    put("allowReply", item.optBoolean("allowReply", true))
                    if (primaryId.isNotEmpty()) put("deviceId", primaryId)
                })
            }
        }

        if (dispatchArr.length() > 0) {
            MainActivity.dispatchIncomingSms(dispatchArr.toString())
        }
        return deliveredCount
    }
}
