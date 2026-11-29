package dev.tentacle.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.Telephony
import dev.tentacle.core.SmsRecord
import dev.tentacle.core.SmsSource

/** Thin live reader for the system SMS provider; all policy lives in `:core` `SmsInbox`. */
class SmsProviderSource(context: Context) : SmsSource {
    private val app = context.applicationContext

    override fun permissionGranted(): Boolean =
        app.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    override fun scan(sinceMs: Long, types: Set<Int>?, visit: (SmsRecord) -> Boolean) {
        val selection = buildString {
            append("${Telephony.Sms.DATE} > ?")
            if (types != null) append(" AND ${Telephony.Sms.TYPE} IN (${types.joinToString(",") { "?" }})")
        }
        val args = arrayOf(sinceMs.toString()) + types.orEmpty().map(Int::toString)
        val cursor = try {
            open(PROJECTION, selection, args)
        } catch (_: IllegalArgumentException) {
            // Some vendor providers lack sub_id; the field is optional in the API.
            open(PROJECTION.filter { it != Telephony.Sms.SUBSCRIPTION_ID }.toTypedArray(), selection, args)
        } catch (_: SecurityException) {
            null // Permission revoked between the check and the query.
        } ?: return
        cursor.use {
            val id = it.getColumnIndexOrThrow(Telephony.Sms._ID)
            val thread = it.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID)
            val address = it.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val body = it.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val date = it.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val dateSent = it.getColumnIndex(Telephony.Sms.DATE_SENT)
            val type = it.getColumnIndexOrThrow(Telephony.Sms.TYPE)
            val read = it.getColumnIndex(Telephony.Sms.READ)
            val subscription = it.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
            while (it.moveToNext()) {
                val record = SmsRecord(
                    id = it.getLong(id),
                    threadId = it.getLong(thread),
                    address = it.getString(address),
                    body = it.getString(body),
                    dateMs = it.getLong(date),
                    dateSentMs = it.optionalLong(dateSent),
                    type = it.getInt(type),
                    read = it.optionalLong(read) == 1L,
                    subscriptionId = it.optionalLong(subscription)?.toInt(),
                )
                if (!visit(record)) break
            }
        }
    }

    private fun open(projection: Array<String>, selection: String, args: Array<String>): Cursor? =
        app.contentResolver.query(
            Telephony.Sms.CONTENT_URI, projection, selection, args,
            "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC",
        )

    private fun Cursor.optionalLong(index: Int): Long? =
        if (index < 0 || isNull(index)) null else getLong(index)

    private companion object {
        val PROJECTION = arrayOf(
            Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
            Telephony.Sms.DATE, Telephony.Sms.DATE_SENT, Telephony.Sms.TYPE, Telephony.Sms.READ,
            Telephony.Sms.SUBSCRIPTION_ID,
        )
    }
}
