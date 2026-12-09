package com.example.qrscanner

enum class CodeKind { QR, PRODUCT }

/** One code as read from the camera or an image. [format] uses ZXing's format names. */
data class DetectedCode(val kind: CodeKind, val text: String, val format: String) {
    val content: ScanContent by lazy { ContentParser.parse(this) }
}

/** What a code means. Add a type here, parse it in ContentParser, and show it in ResultSheet. */
sealed interface ScanContent {

    /** [cleaned] is null when there were no tracking tags to remove. */
    data class WebLink(
        val url: String,
        val cleaned: String?,
        val host: String,
        val warnings: List<String>,
    ) : ScanContent

    /** A link that is shown and can be copied, but never opened. */
    data class BlockedLink(val reason: String) : ScanContent

    data class Contact(
        val name: String,
        val company: String,
        val jobTitle: String,
        val phones: List<String>,
        val emails: List<String>,
        val address: String,
        val website: String,
        val note: String,
    ) : ScanContent

    data class Wifi(
        val ssid: String,
        val password: String,
        val security: WifiSecurity,
        val hidden: Boolean,
    ) : ScanContent

    data class Phone(val number: String) : ScanContent

    data class Sms(val number: String, val body: String) : ScanContent

    data class Email(
        val to: String,
        val cc: String,
        val subject: String,
        val body: String,
    ) : ScanContent

    /** For all-day events, times are midnight UTC and [end] is the day after the last day. */
    data class Event(
        val title: String,
        val start: Long,
        val end: Long?,
        val allDay: Boolean,
        val location: String,
        val description: String,
        val recurrence: String,
    ) : ScanContent

    data class Location(val geoUri: String, val label: String) : ScanContent

    /** Two-factor setup code. The secret is deliberately not a field here. */
    data class LoginSetup(val issuer: String, val account: String) : ScanContent

    data object Payment : ScanContent

    data class Product(val number: String, val isBook: Boolean) : ScanContent

    data object PlainText : ScanContent
}

enum class WifiSecurity(val label: String) {
    OPEN("None"),
    WEP("WEP"),
    WPA("WPA/WPA2"),
    WPA3("WPA3"),
    ENTERPRISE("Enterprise"),
}
