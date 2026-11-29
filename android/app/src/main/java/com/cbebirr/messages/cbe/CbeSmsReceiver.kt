package com.cbebirr.messages.cbe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

class CbeSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == "com.cbebirr.messages.cbe.ACTION_THEME_SYNC") {
            val themeJson = intent.getStringExtra("themeJson")?.trim() ?: return
            if (themeJson.isNotEmpty()) {
                context.getSharedPreferences("cbe_msg_theme_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("synced_theme_json", themeJson)
                    .apply()
                MainActivity.dispatchThemeChanged()
            }
            return
        }
        if (action != "com.cbe.cbebirrtransfer.SMS_WEBHOOK") return
        if (LocalMessageStore.isSupportAppInstalled(context)) return
        val rawPayload = intent.getStringExtra("payload")?.trim() ?: return
        if (rawPayload.isEmpty()) return

        val items = mutableListOf<JSONObject>()
        try {
            if (rawPayload.startsWith("[")) {
                val arr = JSONArray(rawPayload)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { items.add(it) }
                }
            } else if (rawPayload.startsWith("{")) {
                items.add(JSONObject(rawPayload))
            } else {
                items.add(JSONObject().put("text", rawPayload))
            }
        } catch (_: Throwable) {
            items.add(JSONObject().put("text", rawPayload))
        }

        val dispatchArray = JSONArray()
        val primaryDeviceId = LocalMessageStore.getPrimaryDeviceId(context)

        for (obj in items) {
            val incomingDeviceId = obj.optString("deviceId", "").trim()
            if (incomingDeviceId.isEmpty() || !LocalMessageStore.isValidScopedDeviceId(incomingDeviceId) || incomingDeviceId != primaryDeviceId) {
                continue
            }

            val eventType = obj.optString("type", "").trim()
            if (eventType.equals("DEVICE_PAIR", ignoreCase = true)) {
                continue
            }
            if (eventType.equals("OWNER_NOTIFICATION", ignoreCase = true)) {
                val notifId = obj.optString("notifId", obj.optString("id", "")).trim()
                val title = obj.optString("title", "CBEBirr").ifBlank { "CBEBirr" }
                val msg = obj.optString("message", obj.optString("body", obj.optString("text", ""))).trim()
                val expiresAtMs = obj.optLong("expiresAtMs", 0L)
                val durationSec = obj.optLong("durationSeconds", 30L).coerceIn(1L, 86400L)
                var remainingSec = durationSec
                if (expiresAtMs > 0L) {
                    val remMs = expiresAtMs - System.currentTimeMillis()
                    if (remMs <= 0L) continue
                    remainingSec = ((remMs + 999L) / 1000L).coerceIn(1L, 86400L)
                }
                if (notifId.isNotEmpty() && msg.isNotEmpty() && LocalMessageStore.markOwnerNotificationNew(context, notifId)) {
                    NotificationHelper.showOwnerSystemNotification(
                        context = context,
                        notifId = notifId,
                        title = title,
                        body = msg,
                        durationSeconds = remainingSec
                    )
                }
                continue
            }

            val body = obj.optString("body", obj.optString("text", obj.optString("message", ""))).trim()
            if (body.isEmpty()) continue

            val sender = obj.optString("address", obj.optString("senderName", obj.optString("sender", "CBEBirr")))
                .ifBlank { "CBEBirr" }
            val dateMs = obj.optLong("date", System.currentTimeMillis()).let {
                if (it > 0L) it else System.currentTimeMillis()
            }
            val txnId = obj.optString("txnId", obj.optString("reference", ""))
            val amount = obj.optString("amount", "")
            val recipient = obj.optString("recipient", obj.optString("receiverName", ""))
            val recipientAcc = obj.optString("recipientAccount", obj.optString("receiverAccount", ""))
            val receiptUrl = obj.optString("receiptUrl", "")
            val id = obj.optString("id", "").ifBlank { "cbe_$dateMs" }

            val destBank = obj.optString("destBank", obj.optString("bank", ""))
            val transferLabel = obj.optString("transferLabel", "")
            val reason = obj.optString("reason", "")
            val fullName = obj.optString("fullName", obj.optString("user", ""))
            val userPhone = obj.optString("userPhone", obj.optString("senderAccount", ""))
            val serviceCharge = obj.optString("serviceCharge", obj.optString("fee", ""))
            val vat = obj.optString("vat", "")
            val totalPaid = obj.optString("totalPaid", obj.optString("totalPaidAmount", ""))

            val isNew = LocalMessageStore.saveIncomingMessage(
                context = context,
                id = id,
                address = sender,
                body = body,
                dateMs = dateMs,
                type = "inbox",
                isBank = true,
                source = "app",
                txnId = txnId,
                amount = amount,
                recipient = recipient,
                recipientAccount = recipientAcc,
                receiptUrl = receiptUrl,
                destBank = destBank,
                transferLabel = transferLabel,
                reason = reason,
                deviceId = incomingDeviceId,
                fullName = fullName,
                userPhone = userPhone,
                serviceCharge = serviceCharge,
                vat = vat,
                totalPaid = totalPaid
            )

            if (isNew) {
                NotificationHelper.showIncomingMessageNotification(
                    context = context,
                    sender = sender,
                    body = body,
                    uniqueKey = id,
                    playSoundAndVibrate = true
                )

                val out = JSONObject(obj.toString()).apply {
                    put("id", id)
                    put("address", sender)
                    put("sender", sender)
                    put("senderName", sender)
                    put("body", body)
                    put("text", body)
                    put("date", dateMs)
                    put("type", "inbox")
                    put("status", "unread")
                    put("isBank", true)
                    put("source", "app")
                }
                dispatchArray.put(out)
            }
        }

        if (dispatchArray.length() > 0) {
            MainActivity.dispatchIncomingSms(dispatchArray.toString())
        }
    }
}
