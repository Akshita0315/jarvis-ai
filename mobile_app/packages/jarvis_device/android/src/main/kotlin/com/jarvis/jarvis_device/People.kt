package com.jarvis.jarvis_device

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.jarvis.jarvis_device.policy.App
import com.jarvis.jarvis_device.policy.ContactAccess
import com.jarvis.jarvis_device.policy.Person
import com.jarvis.jarvis_device.policy.ToolError
import java.util.concurrent.atomic.AtomicInteger

internal fun Context.has(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun Context.require(permission: String, name: String) {
    if (!has(permission)) {
        throw ToolError("needs_permission", "Allow $name for JARVIS first, in JARVIS setup.")
    }
}

/** Contacts, calls and messages. Contacts are only ever read. */
internal class ContactsAndCalls(
    private val context: Context, private val launcher: Launcher,
) : ContactAccess {
    private val telephony get() = context.getSystemService(TelephonyManager::class.java)

    override fun contactsLike(name: String): List<Person> {
        context.require(Manifest.permission.READ_CONTACTS, "contacts")
        return withNumbers(Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(name)))
    }

    override fun allContacts(): List<Person> {
        context.require(Manifest.permission.READ_CONTACTS, "contacts")
        return withNumbers(Phone.CONTENT_URI)
    }

    private fun withNumbers(uri: Uri) = find(
        uri, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.CONTACT_ID,
        Phone.IS_SUPER_PRIMARY,
    )

    override fun contactWith(number: String): Person? {
        if (!context.has(Manifest.permission.READ_CONTACTS)) return null
        return find(
            Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
            PhoneLookup.DISPLAY_NAME, PhoneLookup.NUMBER, PhoneLookup.TYPE, PhoneLookup.LABEL,
            PhoneLookup.CONTACT_ID,
        ).firstOrNull()
    }

    /** [columns]: name, number, type, label, contact, and perhaps whether it is the main one. */
    private fun find(uri: Uri, vararg columns: String): List<Person> {
        val rows = context.contentResolver.query(uri, columns, null, null, null)
            ?: throw ToolError("no_contacts", "I could not read your contacts.")
        return rows.use {
            generateSequence { if (it.moveToNext()) it else null }.mapNotNull { row ->
                Person(
                    name = row.getString(0) ?: return@mapNotNull null,
                    number = row.getString(1) ?: return@mapNotNull null,
                    label = Phone.getTypeLabel(
                        context.resources, row.getInt(2), row.getString(3),
                    ).toString(),
                    contact = row.getLong(4),
                    isMain = columns.size > 5 && row.getInt(5) != 0,
                )
            }.toList()
        }
    }

    override fun isEmergencyNumber(number: String) = try {
        telephony.isEmergencyNumber(number)
    } catch (_: RuntimeException) {
        // No phone service. The well-known numbers are checked separately.
        false
    }

    override fun call(number: String) {
        context.require(Manifest.permission.CALL_PHONE, "phone calls")
        launcher.start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))
    }

    override fun openDialler(number: String) =
        launcher.start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))

    override fun sendSms(person: Person, message: String) {
        context.require(Manifest.permission.SEND_SMS, "SMS")
        val sim = SubscriptionManager.getDefaultSmsSubscriptionId()
        if (sim == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            throw ToolError("no_sim", "Choose a SIM for messages in Android's settings first.")
        }
        val sms = context.getSystemService(SmsManager::class.java).createForSubscriptionId(sim)
        val parts = sms.divideMessage(message)
        val id = SmsResultReceiver.lastId.incrementAndGet()
        val intent = Intent(context, SmsResultReceiver::class.java)
            .setAction("$id").putExtra(SmsResultReceiver.EXTRA_TO, person.name.ifEmpty { person.number })
        val sent = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_IMMUTABLE)
        sms.sendMultipartTextMessage(
            person.number, null, parts, ArrayList(parts.map { sent }), null,
        )
    }

    override fun openChat(app: App, number: String, message: String?) {
        val country = telephony.networkCountryIso.ifEmpty { telephony.simCountryIso }.uppercase()
        val full = PhoneNumberUtils.formatNumberToE164(number, country)
            ?: throw ToolError("bad_number", "That number needs its country code first.")
        launcher.start(
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://api.whatsapp.com/send").buildUpon()
                    .appendQueryParameter("phone", full.removePrefix("+"))
                    .apply { if (message != null) appendQueryParameter("text", message) }.build(),
            ).setPackage(app.packageName),
        )
    }
}

/** Android reports later whether an SMS left the phone. It is never sent again. */
class SmsResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (resultCode == Activity.RESULT_OK) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Messages not sent", NotificationManager.IMPORTANCE_HIGH),
        )
        notifications.notify(
            intent.action, 0,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("Message not sent")
                .setContentText("Your SMS to ${intent.getStringExtra(EXTRA_TO)} was not sent.")
                .setAutoCancel(true)
                .build(),
        )
    }

    internal companion object {
        const val EXTRA_TO = "to"
        private const val CHANNEL = "sms"
        val lastId = AtomicInteger((System.currentTimeMillis() / 1000).toInt())
    }
}
