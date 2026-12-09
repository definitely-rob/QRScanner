package com.example.qrscanner

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.net.IDN
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Works out what a code contains. Never acts on it. */
object ContentParser {

    private val PAYMENT_SCHEMES = setOf(
        "bitcoin", "bitcoincash", "litecoin", "dogecoin", "ethereum", "monero", "lightning",
        "solana", "dash", "zcash", "ripple", "cardano", "tron", "stellar", "upi",
    )

    /** Blocked even without "//" after the colon. Anything else with "://" is blocked as well. */
    private val BLOCKED_SCHEMES = setOf(
        "http", "https", "javascript", "data", "file", "content", "intent", "android-app",
        "market", "about", "blob", "view-source",
    )

    private val SCHEME = Regex(
        "^([a-z][a-z0-9+.\\-]*):(.*)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    fun parse(code: DetectedCode): ScanContent {
        if (code.kind == CodeKind.PRODUCT) return product(code.text)
        val text = code.text.trim()
        // Checked first, so that a damaged login code can never be shown as plain text.
        if (text.hasPrefix("otpauth:") || text.hasPrefix("otpauth-migration:")) return login(text)
        return runCatching { parseText(text) }.getOrDefault(ScanContent.PlainText)
    }

    private fun parseText(text: String): ScanContent {
        val parsed: ScanContent? = when {
            text.hasPrefix("http://") || text.hasPrefix("https://") -> web(text)
            // A bare "www." address needs a scheme before it can be opened.
            text.hasPrefix("www.") && text.none { it.isWhitespace() } -> web("https://$text")
            text.hasPrefix("WIFI:") -> wifi(text.drop(5))
            text.hasPrefix("BEGIN:VCARD") -> vCard(text)
            text.hasPrefix("MECARD:") -> meCard(text.drop(7))
            text.hasPrefix("BEGIN:VCALENDAR") || text.hasPrefix("BEGIN:VEVENT") -> event(text)
            text.hasPrefix("mailto:") -> mailto(text.drop(7))
            text.hasPrefix("MATMSG:") -> matmsg(text.drop(7))
            text.hasPrefix("tel:") -> ScanContent.Phone(Uri.decode(text.drop(4)).trim())
            text.hasPrefix("sms:") || text.hasPrefix("smsto:") ||
                text.hasPrefix("mms:") || text.hasPrefix("mmsto:") -> sms(text.substringAfter(':'))
            text.hasPrefix("geo:") -> location(text.drop(4))
            text.hasPrefix("BCD\n") || text.hasPrefix("BCD\r\n") -> ScanContent.Payment // SEPA transfer
            text.startsWith("000201") && text.length > 30 -> ScanContent.Payment // EMV merchant code
            text.hasPrefix("lnbc") && text.length > 50 -> ScanContent.Payment // Lightning invoice
            else -> null
        }
        return parsed ?: otherScheme(text) ?: ScanContent.PlainText
    }

    private fun otherScheme(text: String): ScanContent? {
        val match = SCHEME.find(text) ?: return null
        val scheme = match.groupValues[1].lowercase()
        return when {
            scheme in PAYMENT_SCHEMES -> ScanContent.Payment
            scheme in BLOCKED_SCHEMES || match.groupValues[2].startsWith("//") -> ScanContent.BlockedLink(
                "This \"$scheme\" link isn't a normal web link, so it can't be opened from here.",
            )
            else -> null
        }
    }

    // ---- Products ----

    private fun product(number: String): ScanContent.Product {
        // 978 and 979 are books, except 9790, which is sheet music.
        val isBook = number.length == 13 &&
            (number.startsWith("978") || number.startsWith("979")) && !number.startsWith("9790")
        return ScanContent.Product(number, isBook)
    }

    // ---- Login setup (2FA) ----

    private fun login(text: String): ScanContent.LoginSetup {
        if (text.hasPrefix("otpauth-migration:")) {
            return ScanContent.LoginSetup(issuer = "Authenticator export", account = "")
        }
        return runCatching {
            val uri = Uri.parse(text)
            val label = uri.path.orEmpty().trim('/')
            val labelIssuer = label.substringBefore(':', "").trim()
            ScanContent.LoginSetup(
                issuer = uri.getQueryParameter("issuer")?.takeIf { it.isNotBlank() } ?: labelIssuer,
                account = label.substringAfter(':').trim(),
            )
        }.getOrDefault(ScanContent.LoginSetup("", ""))
    }

    // ---- Web links ----

    private fun web(url: String): ScanContent {
        val malformed = ScanContent.BlockedLink(
            "This web link has characters that could hide where it really goes, so it can't be opened from here.",
        )
        val suspicious = url.any {
            it.isWhitespace() || it.isISOControl() || it == '\\' || it.category == CharCategory.FORMAT
        }
        if (suspicious) return malformed

        val authority = url.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
        val hostAndPort = authority.substringAfterLast('@')
        val host: String
        if (hostAndPort.startsWith("[")) {
            host = hostAndPort.substringBefore(']') + "]" // IPv6 address
        } else {
            val name = hostAndPort.substringBefore(':')
            if (name.isEmpty() || '%' in name) return malformed
            host = runCatching { IDN.toASCII(name, IDN.ALLOW_UNASSIGNED).lowercase() }.getOrNull()
                ?: return malformed
        }

        val warnings = buildList {
            if ('@' in authority) add("The text before the @ is not the website. The real site is $host.")
            if ("xn--" in host) add("This address uses special letters that can imitate another site.")
            if (url.hasPrefix("http://")) add("This link is not encrypted (http).")
        }
        return ScanContent.WebLink(
            url = url,
            cleaned = LinkCleaner.clean(url).takeIf { it != url },
            host = host,
            warnings = warnings,
        )
    }

    // ---- Wi-Fi ----

    private fun wifi(body: String): ScanContent? {
        val fields = readFields(body).toMap()
        val ssid = unquoteHex(fields["S"].orEmpty())
        if (ssid.isEmpty()) return null
        val password = unquoteHex(fields["P"].orEmpty())
        val type = fields["T"].orEmpty().uppercase()
        val security = when {
            "EAP" in type || !fields["E"].isNullOrEmpty() -> WifiSecurity.ENTERPRISE
            type == "WEP" -> WifiSecurity.WEP
            type == "NOPASS" || password.isEmpty() -> WifiSecurity.OPEN
            type == "SAE" || type == "WPA3" -> WifiSecurity.WPA3
            else -> WifiSecurity.WPA
        }
        return ScanContent.Wifi(ssid, password, security, hidden = fields["H"].equals("true", ignoreCase = true))
    }

    /** Names made only of hex digits are wrapped in quotes to mark them as ordinary text. */
    private fun unquoteHex(value: String): String {
        if (value.length < 3 || !value.startsWith('"') || !value.endsWith('"')) return value
        val inner = value.substring(1, value.length - 1)
        return if (inner.all { it.isHexDigit() }) inner else value
    }

    // ---- Contacts ----

    private fun meCard(body: String): ScanContent? {
        val fields = readFields(body)
        fun all(key: String) = fields.filter { it.first == key && it.second.isNotBlank() }.map { it.second }
        fun one(key: String) = all(key).firstOrNull().orEmpty()
        // Written as "Family,Given".
        val name = one("N").split(',').map { it.trim() }.filter { it.isNotEmpty() }.reversed().joinToString(" ")
        return contact(
            name = name,
            company = one("ORG"),
            jobTitle = one("TITLE"),
            phones = all("TEL"),
            emails = all("EMAIL"),
            address = one("ADR"),
            website = one("URL"),
            note = one("NOTE"),
        )
    }

    private fun vCard(text: String): ScanContent? {
        val lines = contentLines(text)
        fun all(key: String): List<String> = lines.filter { it.name == key && it.value.isNotBlank() }.map { it.value }
        fun one(key: String): String =
            all(key).firstOrNull()?.let { unescape(it, newlines = true).trim() }.orEmpty()
        fun parts(key: String): List<String> =
            splitUnescaped(all(key).firstOrNull().orEmpty(), ';').map { unescape(it, newlines = true).trim() }

        val name = one("FN").ifEmpty {
            // N holds family, given, middle, prefix, suffix. Shown as prefix, given, middle, family, suffix.
            val n = parts("N")
            listOf(3, 1, 2, 0, 4).mapNotNull { n.getOrNull(it) }.filter { it.isNotEmpty() }.joinToString(" ")
        }
        return contact(
            name = name,
            company = parts("ORG").filter { it.isNotEmpty() }.joinToString(", "),
            jobTitle = one("TITLE"),
            phones = all("TEL").map { unescape(it, newlines = false).removePrefix("tel:").trim() },
            emails = all("EMAIL").map { unescape(it, newlines = false).removePrefix("mailto:").trim() },
            address = parts("ADR").filter { it.isNotEmpty() }.joinToString(", "),
            website = one("URL"),
            note = one("NOTE"),
        )
    }

    private fun contact(
        name: String,
        company: String,
        jobTitle: String,
        phones: List<String>,
        emails: List<String>,
        address: String,
        website: String,
        note: String,
    ): ScanContent? {
        if (name.isEmpty() && company.isEmpty() && phones.isEmpty() && emails.isEmpty()) return null
        return ScanContent.Contact(name, company, jobTitle, phones, emails, address, website, note)
    }

    // ---- Email, SMS, location ----

    private fun mailto(body: String): ScanContent {
        val query = queryFields(body.substringAfter('?', ""))
        val to = listOf(Uri.decode(body.substringBefore('?')), query["to"].orEmpty())
            .filter { it.isNotBlank() }.joinToString(",")
        // Only these fields are kept. Attachments and other headers are dropped.
        return ScanContent.Email(to, query["cc"].orEmpty(), query["subject"].orEmpty(), query["body"].orEmpty())
    }

    private fun matmsg(body: String): ScanContent {
        val fields = readFields(body).toMap()
        return ScanContent.Email(
            to = fields["TO"].orEmpty(),
            cc = "",
            subject = fields["SUB"].orEmpty(),
            body = fields["BODY"].orEmpty(),
        )
    }

    /** Handles both "number?body=text" and "number:text". */
    private fun sms(body: String): ScanContent {
        if (':' in body.substringBefore('?')) {
            return ScanContent.Sms(Uri.decode(body.substringBefore(':')).trim(), body.substringAfter(':'))
        }
        val query = queryFields(body.substringAfter('?', ""))
        return ScanContent.Sms(Uri.decode(body.substringBefore('?')).trim(), query["body"].orEmpty())
    }

    private fun queryFields(query: String): Map<String, String> =
        query.split('&').filter { '=' in it }.associate {
            it.substringBefore('=').lowercase() to Uri.decode(it.substringAfter('='))
        }

    private fun location(body: String): ScanContent? {
        val coordinates = body.substringBefore('?').substringBefore(';').split(',')
            .mapNotNull { it.trim().toDoubleOrNull() }
        if (coordinates.size < 2) return null
        val (latitude, longitude) = coordinates
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val place = queryFields(body.substringAfter('?', ""))["q"].orEmpty().replace('+', ' ')
        return ScanContent.Location(
            geoUri = "geo:$body", // Android only matches a lowercase "geo:".
            label = place.ifBlank { "$latitude, $longitude" },
        )
    }

    // ---- Calendar events ----

    private class EventTime(val millis: Long, val allDay: Boolean)

    private fun event(text: String): ScanContent? {
        // First VEVENT only, skipping anything nested inside it, such as alarms.
        val fields = mutableMapOf<String, ContentLine>()
        var inEvent = false
        var nested = 0
        for (line in contentLines(text)) {
            val isEvent = line.value.trim().equals("VEVENT", ignoreCase = true)
            if (line.name == "END" && isEvent) break
            if (line.name == "BEGIN" && isEvent) {
                inEvent = true
            } else if (inEvent) {
                when (line.name) {
                    "BEGIN" -> nested++
                    "END" -> nested--
                    else -> if (nested == 0) fields.putIfAbsent(line.name, line)
                }
            }
        }
        fun value(key: String): String = fields[key]?.let { unescape(it.value, newlines = true).trim() }.orEmpty()

        val start = fields["DTSTART"]?.let { eventTime(it) } ?: return null
        val end = fields["DTEND"]?.let { eventTime(it) }?.millis
            ?: duration(value("DURATION"))?.let { start.millis + it.toMillis() }
        return ScanContent.Event(
            title = value("SUMMARY"),
            start = start.millis,
            end = end?.takeIf { it > start.millis },
            allDay = start.allDay,
            location = value("LOCATION"),
            description = value("DESCRIPTION"),
            recurrence = value("RRULE"),
        )
    }

    private fun eventTime(line: ContentLine): EventTime? = runCatching {
        val value = line.value.trim().uppercase()
        if ('T' in value) {
            val digits = value.removeSuffix("Z").let { if (it.length == 13) it + "00" else it }
            val local = LocalDateTime.parse(digits, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            val zone: ZoneId = if (value.endsWith("Z")) ZoneOffset.UTC else timeZone(line)
            EventTime(local.atZone(zone).toInstant().toEpochMilli(), allDay = false)
        } else {
            val date = LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE)
            EventTime(date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), allDay = true)
        }
    }.getOrNull()

    private fun timeZone(line: ContentLine): ZoneId {
        val id = line.params.firstOrNull { it.hasPrefix("TZID=") }?.drop(5)?.trim('"')
            ?: return ZoneId.systemDefault()
        return runCatching { ZoneId.of(id) }.getOrDefault(ZoneId.systemDefault())
    }

    private fun duration(value: String): Duration? {
        val weeks = Regex("^P(\\d+)W$").find(value)?.groupValues?.get(1)?.toLongOrNull()
        return if (weeks != null) Duration.ofDays(weeks * 7) else runCatching { Duration.parse(value) }.getOrNull()
    }

    // ---- Shared text handling ----

    private fun String.hasPrefix(prefix: String): Boolean = startsWith(prefix, ignoreCase = true)

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /** Reads "KEY:value;KEY:value;;" as used by Wi-Fi, MeCard and MATMSG codes. */
    private fun readFields(body: String): List<Pair<String, String>> =
        splitUnescaped(body, ';').filter { ':' in it }.map {
            it.substringBefore(':').trim().uppercase() to unescape(it.substringAfter(':'), newlines = false)
        }

    private fun splitUnescaped(text: String, delimiter: Char): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                current.append(c).append(text[i + 1])
                i += 2
                continue
            }
            if (c == delimiter) {
                parts.add(current.toString())
                current.setLength(0)
            } else {
                current.append(c)
            }
            i++
        }
        parts.add(current.toString())
        return parts
    }

    private fun unescape(text: String, newlines: Boolean): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                val next = text[i + 1]
                out.append(if (newlines && (next == 'n' || next == 'N')) '\n' else next)
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private class ContentLine(val name: String, val params: List<String>, val value: String)

    /** Reads the "NAME;PARAM=x:value" lines used by vCard and iCalendar. */
    private fun contentLines(text: String): List<ContentLine> {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n')
            .replace(Regex("\n[ \t]"), "") // Long lines are folded onto indented ones.
            .split('\n')
        val result = mutableListOf<ContentLine>()
        var i = 0
        while (i < lines.size) {
            var line = lines[i]
            i++
            val quotedPrintable = line.substringBefore(':').contains("QUOTED-PRINTABLE", ignoreCase = true)
            while (quotedPrintable && line.endsWith("=") && i < lines.size) {
                line = line.dropLast(1) + lines[i]
                i++
            }

            val colon = colonOutsideQuotes(line)
            if (colon <= 0) continue
            val head = line.substring(0, colon).split(';')
            val value = line.substring(colon + 1)
            result.add(
                ContentLine(
                    name = head[0].substringAfterLast('.').trim().uppercase(), // Drops grouping, as in "item1.TEL".
                    params = head.drop(1),
                    value = if (quotedPrintable) decodeQuotedPrintable(value) else value,
                ),
            )
        }
        return result
    }

    private fun colonOutsideQuotes(line: String): Int {
        var inQuotes = false
        for (i in line.indices) {
            if (line[i] == '"') inQuotes = !inQuotes
            if (line[i] == ':' && !inQuotes) return i
        }
        return -1
    }

    private fun decodeQuotedPrintable(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < bytes.size) {
            val decoded = if (bytes[i] == '='.code.toByte() && i + 2 < bytes.size) {
                String(bytes, i + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16)
            } else {
                null
            }
            if (decoded != null) {
                out.write(decoded)
                i += 3
            } else {
                out.write(bytes[i].toInt())
                i++
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
