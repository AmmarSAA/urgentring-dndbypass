package com.dndbypass.urgentring.ui.common

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.result.contract.ActivityResultContract

/**
 * Opens the system contact picker filtered to phone numbers, so the user chooses the exact
 * number (mobile vs. home vs. work) instead of the app guessing one. Returns the picked
 * phone data row's URI (read access is granted by the picker), or null if cancelled.
 * Launch with `launcher.launch(Unit)`.
 */
class PickPhoneNumber : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

/**
 * Resolves a picked URI to (displayName, phoneNumber). Accepts either a phone data row from
 * [PickPhoneNumber] (exact number the user chose) or a whole-contact URI (prefers the
 * contact's default number, then a mobile number, then any number). Either value may be null
 * — e.g. a number of null means the contact has no phone number. Never throws.
 */
fun resolvePickedContact(context: Context, uri: Uri): Pair<String?, String?> = try {
    if (isPhoneDataUri(uri)) resolvePhoneRow(context, uri) else resolveWholeContact(context, uri)
} catch (e: SecurityException) {
    null to null
} catch (e: IllegalArgumentException) {
    null to null
}

private fun isPhoneDataUri(uri: Uri): Boolean {
    val first = uri.pathSegments.firstOrNull()
    return first == "data" || first == "phones"
}

private fun resolvePhoneRow(context: Context, uri: Uri): Pair<String?, String?> {
    val projection = arrayOf(
        ContactsContract.CommonDataKinds.Phone.NUMBER,
        ContactsContract.Contacts.DISPLAY_NAME
    )
    context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return null to null
        val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        val nameIndex = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
        val number = if (numberIndex >= 0) cursor.getString(numberIndex) else null
        val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
        return name to number?.takeIf { it.isNotBlank() }
    }
    return null to null
}

private fun resolveWholeContact(context: Context, contactUri: Uri): Pair<String?, String?> {
    context.contentResolver.query(contactUri, null, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return null to null
        val idIndex = cursor.getColumnIndex(ContactsContract.Contacts._ID)
        val nameIndex = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
        val hasPhoneIndex = cursor.getColumnIndex(ContactsContract.Contacts.HAS_PHONE_NUMBER)
        val contactId = if (idIndex >= 0) cursor.getString(idIndex) else null
        val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
        val hasPhone = hasPhoneIndex >= 0 && cursor.getInt(hasPhoneIndex) > 0
        if (contactId == null || !hasPhone) return name to null

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY
            ),
            "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
            arrayOf(contactId),
            null
        )?.use { phoneCursor ->
            val numberIndex = phoneCursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val typeIndex = phoneCursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
            val primaryIndex = phoneCursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY)
            var primary: String? = null
            var mobile: String? = null
            var any: String? = null
            while (phoneCursor.moveToNext()) {
                val number = if (numberIndex >= 0) phoneCursor.getString(numberIndex) else null
                if (number.isNullOrBlank()) continue
                if (any == null) any = number
                if (mobile == null && typeIndex >= 0 &&
                    phoneCursor.getInt(typeIndex) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                ) {
                    mobile = number
                }
                if (primary == null && primaryIndex >= 0 && phoneCursor.getInt(primaryIndex) > 0) primary = number
            }
            return name to (primary ?: mobile ?: any)
        }
        return name to null
    }
    return null to null
}
