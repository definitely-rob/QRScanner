package com.example.qrscanner

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultSheet(
    results: List<DetectedCode>,
    selected: DetectedCode?,
    request: ScanRequest?,
    actions: Actions,
    onSelect: (DetectedCode?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selected == null) {
                CodeList(results, onSelect)
            } else {
                CodeDetails(selected, request, actions)
                if (results.size > 1) {
                    TextButton(onClick = { onSelect(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Back to all ${results.size} codes")
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Keep scanning") }
        }
    }
}

@Composable
private fun CodeList(results: List<DetectedCode>, onSelect: (DetectedCode?) -> Unit) {
    Text("${results.size} codes found", style = MaterialTheme.typography.headlineSmall)
    results.forEach { code ->
        Column(Modifier.fillMaxWidth().clickable { onSelect(code) }.padding(vertical = 12.dp)) {
            Text(titleOf(code.content), style = MaterialTheme.typography.titleMedium)
            Text(
                text = summaryOf(code),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider()
    }
}

@Composable
private fun CodeDetails(code: DetectedCode, request: ScanRequest?, actions: Actions) {
    Text(titleOf(code.content), style = MaterialTheme.typography.headlineSmall)
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { ContentFields(code) }
    }
    if (request != null) {
        // Another app asked for this scan. Nothing is sent until this button is tapped.
        PrimaryButton("Send to ${request.appName}") { actions.returnToCaller(code) }
    } else {
        ContentActions(code, actions)
        // Login secrets go only to an authenticator app, so they get no Copy or Share.
        if (code.content !is ScanContent.LoginSetup) CopyAndShare(code, actions)
    }
}

@Composable
private fun CopyAndShare(code: DetectedCode, actions: Actions) {
    val isWifi = code.content is ScanContent.Wifi
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = { actions.copy(code.text, sensitive = isWifi) }, modifier = Modifier.weight(1f)) {
            Text(if (isWifi) "Copy all" else "Copy")
        }
        OutlinedButton(onClick = { actions.share(code.text) }, modifier = Modifier.weight(1f)) {
            Text("Share")
        }
    }
}

@Composable
private fun ContentFields(code: DetectedCode) {
    when (val content = code.content) {
        is ScanContent.WebLink -> {
            Field("Website", content.host)
            content.warnings.forEach { Warning(it) }
            Field("Full link", code.text)
            Field("Without tracking tags", content.cleaned.orEmpty())
        }
        is ScanContent.BlockedLink -> {
            Warning(content.reason)
            Field("Full link", code.text)
        }
        is ScanContent.Contact -> {
            Field("Name", content.name)
            Field("Company", content.company)
            Field("Job title", content.jobTitle)
            Field("Phone", content.phones.joinToString("\n"))
            Field("Email", content.emails.joinToString("\n"))
            Field("Address", content.address)
            Field("Website", content.website)
            Field("Note", content.note)
        }
        is ScanContent.Wifi -> {
            Field("Network", content.ssid)
            Field("Security", content.security.label)
            if (content.password.isNotEmpty()) PasswordField(content.password)
        }
        is ScanContent.Phone -> Field("Number", content.number)
        is ScanContent.Sms -> {
            Field("To", content.number)
            Field("Message", content.body)
        }
        is ScanContent.Email -> {
            Field("To", content.to)
            Field("Cc", content.cc)
            Field("Subject", content.subject)
            Field("Message", content.body)
        }
        is ScanContent.Event -> {
            Field("Title", content.title)
            Field("When", eventTimeText(content))
            Field("Where", content.location)
            Field("Details", content.description)
            Field("Repeats", content.recurrence)
        }
        is ScanContent.Location -> {
            Field("Place", content.label)
            Field("Full code", code.text)
        }
        is ScanContent.LoginSetup -> {
            Field("Service", content.issuer)
            Field("Account", content.account)
            Field("Secret", "Hidden")
        }
        is ScanContent.Payment -> {
            Warning("Check the details carefully before using this in a payment app.")
            Field("Full code", code.text)
        }
        is ScanContent.Product -> Field(if (content.isBook) "ISBN" else "Barcode", content.number)
        is ScanContent.PlainText -> Field("Content", code.text)
    }
}

@Composable
private fun ContentActions(code: DetectedCode, actions: Actions) {
    when (val content = code.content) {
        is ScanContent.WebLink -> {
            PrimaryButton("Open in browser") { actions.openInBrowser(content.cleaned ?: content.url) }
            if (content.cleaned != null) {
                SecondaryButton("Open original link") { actions.openInBrowser(content.url) }
                SecondaryButton("Copy without tracking tags") { actions.copy(content.cleaned) }
            }
        }
        is ScanContent.Contact -> PrimaryButton("Add contact") { actions.addContact(content) }
        is ScanContent.Wifi -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && actions.canSaveWifi(content)) {
                PrimaryButton("Save network") { actions.saveWifi(content) }
            } else {
                PrimaryButton("Open Wi-Fi settings") { actions.openWifiSettings() }
            }
            if (content.password.isNotEmpty()) {
                SecondaryButton("Copy password") { actions.copy(content.password, sensitive = true) }
            }
        }
        is ScanContent.Phone -> PrimaryButton("Open in phone app") { actions.dial(content.number) }
        is ScanContent.Sms -> PrimaryButton("Write message") { actions.sendSms(content) }
        is ScanContent.Email -> PrimaryButton("Write email") { actions.sendEmail(content) }
        is ScanContent.Event -> PrimaryButton("Add to calendar") { actions.addEvent(content) }
        is ScanContent.Location -> PrimaryButton("Open in maps") { actions.openMap(content) }
        is ScanContent.LoginSetup -> PrimaryButton("Send to authenticator") { actions.sendToAuthenticator(code) }
        is ScanContent.Product -> PrimaryButton("Search the web") { actions.searchProduct(content) }
        is ScanContent.BlockedLink, is ScanContent.Payment, is ScanContent.PlainText -> Unit
    }
}

@Composable
private fun Field(label: String, value: String) {
    if (value.isNotBlank()) {
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun PasswordField(password: String) {
    var visible by remember(password) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { visible = !visible }) {
        Field(
            label = if (visible) "Password (tap to hide)" else "Password (tap to show)",
            value = if (visible) password else "••••••••",
        )
    }
}

@Composable
private fun Warning(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(text) }
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(text) }
}

private fun titleOf(content: ScanContent): String = when (content) {
    is ScanContent.WebLink -> "Web link"
    is ScanContent.BlockedLink -> "Link (can't be opened here)"
    is ScanContent.Contact -> "Contact"
    is ScanContent.Wifi -> "Wi-Fi network"
    is ScanContent.Phone -> "Phone number"
    is ScanContent.Sms -> "Text message"
    is ScanContent.Email -> "Email"
    is ScanContent.Event -> "Calendar event"
    is ScanContent.Location -> "Location"
    is ScanContent.LoginSetup -> "Login setup code"
    is ScanContent.Payment -> "Payment code"
    is ScanContent.Product -> if (content.isBook) "Book" else "Product"
    is ScanContent.PlainText -> "Text"
}

/** Short preview for the list. Never includes a password or login secret. */
private fun summaryOf(code: DetectedCode): String = when (val content = code.content) {
    is ScanContent.Contact -> content.name.ifEmpty { content.company }
    is ScanContent.Wifi -> content.ssid
    is ScanContent.Event -> content.title
    is ScanContent.Location -> content.label
    is ScanContent.LoginSetup ->
        listOf(content.issuer, content.account).filter { it.isNotEmpty() }.joinToString(" · ")
    else -> code.text
}

private fun eventTimeText(event: ScanContent.Event): String {
    if (event.allDay) {
        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        val first = utcDate(event.start)
        val last = event.end?.let { utcDate(it).minusDays(1) } ?: first
        return if (last.isAfter(first)) "${first.format(format)} – ${last.format(format)}" else first.format(format)
    }
    val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    return listOfNotNull(event.start, event.end).joinToString(" – ") {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(format)
    }
}

private fun utcDate(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
