package com.example.qrscanner

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.PersistableBundle
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.RequiresApi

/** Hands results to other apps. Everything here runs only after a tap. */
class Actions(private val activity: Activity, private val launchWifiPanel: (Intent) -> Unit) {

    fun openInBrowser(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
        // Matches browsers only, so that the link can't jump straight into another app.
        intent.selector = Intent(Intent.ACTION_VIEW, Uri.parse("http:")).addCategory(Intent.CATEGORY_BROWSABLE)
        start(intent, "No browser found")
    }

    fun searchProduct(product: ScanContent.Product) {
        val query = if (product.isBook) "ISBN ${product.number}" else product.number
        openInBrowser(SEARCH_URL + Uri.encode(query))
    }

    fun addContact(contact: ScanContent.Contact) {
        val intent = Intent(Intent.ACTION_INSERT).setType(ContactsContract.Contacts.CONTENT_TYPE)
        intent.putText(ContactsContract.Intents.Insert.NAME, contact.name)
        intent.putText(ContactsContract.Intents.Insert.COMPANY, contact.company)
        intent.putText(ContactsContract.Intents.Insert.JOB_TITLE, contact.jobTitle)
        intent.putText(ContactsContract.Intents.Insert.POSTAL, contact.address)
        intent.putText(ContactsContract.Intents.Insert.NOTES, contact.note)
        PHONE_KEYS.zip(contact.phones).forEach { (key, value) -> intent.putText(key, value) }
        EMAIL_KEYS.zip(contact.emails).forEach { (key, value) -> intent.putText(key, value) }
        if (contact.website.isNotEmpty()) {
            val website = ContentValues()
            website.put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE)
            website.put(ContactsContract.CommonDataKinds.Website.URL, contact.website)
            intent.putParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA, arrayListOf(website))
        }
        start(intent, "No contacts app found")
    }

    fun addEvent(event: ScanContent.Event) {
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        intent.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.start)
        if (event.end != null) intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end)
        intent.putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.allDay)
        intent.putText(CalendarContract.Events.TITLE, event.title)
        intent.putText(CalendarContract.Events.EVENT_LOCATION, event.location)
        intent.putText(CalendarContract.Events.DESCRIPTION, event.description)
        intent.putText(CalendarContract.Events.RRULE, event.recurrence)
        start(intent, "No calendar app found")
    }

    fun dial(number: String) {
        start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)), "No phone app found")
    }

    fun sendSms(sms: ScanContent.Sms) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", sms.number, null))
        intent.putText("sms_body", sms.body)
        start(intent, "No messaging app found")
    }

    fun sendEmail(email: ScanContent.Email) {
        val query = listOf("cc" to email.cc, "subject" to email.subject, "body" to email.body)
            .filter { it.second.isNotEmpty() }
            .joinToString("&") { (key, value) -> key + "=" + Uri.encode(value) }
        val address = "mailto:" + Uri.encode(email.to, "@,")
        val uri = if (query.isEmpty()) address else "$address?$query"
        start(Intent(Intent.ACTION_SENDTO, Uri.parse(uri)), "No email app found")
    }

    fun openMap(location: ScanContent.Location) {
        start(Intent(Intent.ACTION_VIEW, Uri.parse(location.geoUri)), "No maps app found")
    }

    /** Always shows the app chooser, so you can see which app will receive the secret. */
    fun sendToAuthenticator(code: DetectedCode) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(code.text.trim()).normalizeScheme())
        start(Intent.createChooser(intent, "Add to authenticator"), "No authenticator app found")
    }

    fun canSaveWifi(wifi: ScanContent.Wifi): Boolean = when (wifi.security) {
        WifiSecurity.OPEN, WifiSecurity.WPA, WifiSecurity.WPA3 -> true
        WifiSecurity.WEP, WifiSecurity.ENTERPRISE -> false
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun saveWifi(wifi: ScanContent.Wifi) {
        try {
            val builder = WifiNetworkSuggestion.Builder().setSsid(wifi.ssid).setIsHiddenSsid(wifi.hidden)
            if (wifi.security == WifiSecurity.WPA) builder.setWpa2Passphrase(wifi.password)
            if (wifi.security == WifiSecurity.WPA3) builder.setWpa3Passphrase(wifi.password)
            val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
            intent.putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(builder.build()))
            launchWifiPanel(intent)
        } catch (e: ActivityNotFoundException) {
            toast("This phone can't save networks from an app")
        } catch (e: RuntimeException) {
            toast("Android doesn't accept this network's details")
        }
    }

    fun openWifiSettings() {
        start(Intent(Settings.ACTION_WIFI_SETTINGS), "Couldn't open Wi-Fi settings")
    }

    fun copy(text: String, sensitive: Boolean = false) {
        val clip = ClipData.newPlainText("Scanned code", text)
        if (sensitive) {
            // Hides the text in the clipboard preview on Android 13 and up.
            val extras = PersistableBundle()
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true)
            clip.description.extras = extras
        }
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        // Android 13 and up shows its own confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast("Copied")
    }

    fun share(text: String) {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        start(Intent.createChooser(intent, null), "Nothing to share with")
    }

    /** Answers a scan request from another app, then closes this screen. */
    fun returnToCaller(code: DetectedCode) {
        val result = Intent().putExtra("SCAN_RESULT", code.text).putExtra("SCAN_RESULT_FORMAT", code.format)
        activity.setResult(Activity.RESULT_OK, result)
        activity.finish()
    }

    private fun start(intent: Intent, failure: String) {
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast(failure)
        } catch (e: SecurityException) {
            toast(failure)
        }
    }

    private fun toast(text: String) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
    }

    private fun Intent.putText(key: String, value: String) {
        if (value.isNotEmpty()) putExtra(key, value)
    }

    private companion object {
        /** Change this to use a different search engine for product barcodes. */
        const val SEARCH_URL = "https://www.google.com/search?q="

        val PHONE_KEYS = listOf(
            ContactsContract.Intents.Insert.PHONE,
            ContactsContract.Intents.Insert.SECONDARY_PHONE,
            ContactsContract.Intents.Insert.TERTIARY_PHONE,
        )
        val EMAIL_KEYS = listOf(
            ContactsContract.Intents.Insert.EMAIL,
            ContactsContract.Intents.Insert.SECONDARY_EMAIL,
            ContactsContract.Intents.Insert.TERTIARY_EMAIL,
        )
    }
}
