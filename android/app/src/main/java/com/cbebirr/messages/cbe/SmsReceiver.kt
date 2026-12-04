package com.cbebirr.messages.cbe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Telephony.Sms.Intents.SMS_DELIVER_ACTION &&
            action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION
        ) {
            return
        }

        // Prevent duplicate processing when this app IS the Default SMS App
        // because Android dispatches both SMS_DELIVER and SMS_RECEIVED.
        val isDefault = LocalMessageStore.isDefaultSmsApp(context)
        if (isDefault && action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION) {
            return
        }

        val smsMessages = try {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        } catch (_: Throwable) {
            null
        } ?: return

        if (smsMessages.isEmpty()) return

        // Group multi-part PDUs by originating address
        val groupedBodies = linkedMapOf<String, StringBuilder>()
        var latestTimestamp = System.currentTimeMillis()

        for (sms in smsMessages) {
            val sender = sms.displayOriginatingAddress ?: sms.originatingAddress ?: "SMS"
            val partBody = sms.displayMessageBody ?: sms.messageBody ?: ""
            if (sms.timestampMillis > 0) {
                latestTimestamp = sms.timestampMillis
            }
            val sb = groupedBodies.getOrPut(sender) { StringBuilder() }
            sb.append(partBody)
        }

        val subId = intent.getIntExtra(
            "subscription",
            intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1)
        )
        val simMeta = LocalMessageStore.resolveSimMetadataForSubId(context, subId)

        val dispatchArray = JSONArray()
        var refreshHiddenOnly = false

        for ((sender, bodyBuilder) in groupedBodies) {
            val fullBody = bodyBuilder.toString().trim()
            if (fullBody.isEmpty()) continue

            val nowMs = if (latestTimestamp > 0) latestTimestamp else System.currentTimeMillis()
            val msgId = "sim_${nowMs}_${sender.hashCode()}"
            val isSimCbe = LocalMessageStore.isSimCbeBirrMessage(sender, fullBody)

            if (isSimCbe) {
                // 1) Silently persist raw SIM CBEBirr SMS inside Hidden Vault (read=true, zero notification, zero System Inbox leak)
                val savedRaw = LocalMessageStore.saveIncomingMessage(
                    context = context,
                    id = msgId,
                    address = sender,
                    body = fullBody,
                    dateMs = nowMs,
                    type = "inbox",
                    isBank = true,
                    source = "sim",
                    simSlot = simMeta.first,
                    subscriptionId = simMeta.second,
                    simCarrier = simMeta.third,
                    hidden = true,
                    isSimCbeHidden = true,
                    forceRead = true
                )
                if (savedRaw) {
                    refreshHiddenOnly = true
                }

                // 2) If it is a CBEBirr credit SMS, convert into Banking-App credit SMS + notification + balance update
                val appCreditJson = LocalMessageStore.processIncomingSimCbeCredit(
                    context = context,
                    sender = sender,
                    body = fullBody,
                    dateMs = nowMs,
                    simSlot = simMeta.first,
                    subscriptionId = simMeta.second,
                    simCarrier = simMeta.third
                )
                if (appCreditJson != null) {
                    NotificationHelper.showIncomingMessageNotification(
                        context = context,
                        sender = "CBEBirr",
                        body = appCreditJson.optString("body", ""),
                        uniqueKey = appCreditJson.optString("id", msgId),
                        playSoundAndVibrate = true
                    )
                    dispatchArray.put(appCreditJson)
                }
                continue
            }

            val isBank = sender.contains("cbe", ignoreCase = true) ||
                fullBody.contains("cbebirr", ignoreCase = true) ||
                fullBody.contains("cbe birr", ignoreCase = true) ||
                fullBody.contains("cbepay", ignoreCase = true)

            // 1) Always persist in local store first
            val isNew = LocalMessageStore.saveIncomingMessage(
                context = context,
                id = msgId,
                address = sender,
                body = fullBody,
                dateMs = nowMs,
                type = "inbox",
                isBank = isBank,
                source = "sim",
                simSlot = simMeta.first,
                subscriptionId = simMeta.second,
                simCarrier = simMeta.third
            )

            // 2) Write to Telephony.Sms.Inbox.CONTENT_URI if Default SMS App (isolated try/catch)
            if (action == Telephony.Sms.Intents.SMS_DELIVER_ACTION || isDefault) {
                LocalMessageStore.tryInsertInboxSms(context, sender, fullBody, nowMs)
            }

            if (isNew) {
                // 3) Trigger high-priority heads-up notification + sound + vibration (normal & manually hidden chats still notify!)
                NotificationHelper.showIncomingMessageNotification(
                    context = context,
                    sender = sender,
                    body = fullBody,
                    uniqueKey = msgId,
                    playSoundAndVibrate = true
                )

                val itemJson = JSONObject().apply {
                    put("id", msgId)
                    put("address", sender)
                    put("sender", sender)
                    put("senderName", sender)
                    put("body", fullBody)
                    put("text", fullBody)
                    put("date", nowMs)
                    put("type", "inbox")
                    put("status", "unread")
                    put("isBank", isBank)
                    put("source", "sim")
                    if (simMeta.first in 1..2) put("simSlot", simMeta.first)
                    if (simMeta.second > 0) put("subscriptionId", simMeta.second)
                    if (simMeta.third.isNotEmpty()) put("simCarrier", simMeta.third)
                }
                dispatchArray.put(itemJson)
            }
        }

        if (dispatchArray.length() > 0) {
            MainActivity.dispatchIncomingSms(dispatchArray.toString())
        } else if (refreshHiddenOnly) {
            MainActivity.refreshMessagesUiIfOpen()
        }
    }
}
