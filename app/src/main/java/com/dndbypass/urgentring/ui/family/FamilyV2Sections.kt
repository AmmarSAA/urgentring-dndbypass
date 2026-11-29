package com.dndbypass.urgentring.ui.family

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.data.ContactLookup
import com.dndbypass.urgentring.data.FamilyPairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.dndbypass.urgentring.data.FamilyRequest
import com.dndbypass.urgentring.locationshare.channel.ChannelSelector
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.family.v2.FamilyMembers
import com.dndbypass.urgentring.locationshare.family.v2.FamilyPayload
import com.dndbypass.urgentring.locationshare.family.v2.FamilyRequestState
import com.dndbypass.urgentring.locationshare.family.v2.IdentityState
import com.dndbypass.urgentring.ui.common.BlockButton
import com.dndbypass.urgentring.ui.common.CalloutCard
import com.dndbypass.urgentring.ui.common.CardTone
import com.dndbypass.urgentring.ui.common.IconTile
import com.dndbypass.urgentring.ui.common.InitialsAvatar
import com.dndbypass.urgentring.ui.common.ListDivider
import com.dndbypass.urgentring.ui.common.OnResumeEffect
import com.dndbypass.urgentring.ui.common.SectionLabel
import com.dndbypass.urgentring.ui.common.SwitchListItem
import com.dndbypass.urgentring.ui.common.TileTone
import com.dndbypass.urgentring.ui.common.UrAlertDialog
import com.dndbypass.urgentring.ui.common.UrCard
import com.dndbypass.urgentring.ui.common.UrListItem
import com.dndbypass.urgentring.ui.locationshare.LocationDisclosureDialog

/**
 * Family v2 on the Family screen (app plan 4.8): your verified number, the family list, add-
 * requests, and "Receive family alerts". The QR pairing part follows below it, as an option.
 */
@Composable
internal fun FamilyV2Section(
    v2: FamilyV2ViewModel,
    qrPairings: List<FamilyPairing>,
    onOpenLocationShare: () -> Unit
) {
    val state by v2.identityState.collectAsState()
    val pending by v2.pending.collectAsState()
    val busy by v2.busy.collectAsState()
    val message by v2.message.collectAsState()
    val notice by v2.notice.collectAsState()
    val candidate by v2.candidate.collectAsState()
    val askBack by v2.askBack.collectAsState()
    val askSent by v2.askSent.collectAsState()
    val requests by v2.requests.collectAsState()
    val contacts by v2.contacts.collectAsState()
    val peers by v2.peers.collectAsState()
    val inboxAlerts by v2.inboxAlerts.collectAsState()
    val disclosureAccepted by v2.disclosureAccepted.collectAsState()
    val verified = state as? IdentityState.Verified

    var showVerify by rememberSaveable { mutableStateOf(false) }
    var showRemove by rememberSaveable { mutableStateOf(false) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showAsk by rememberSaveable { mutableStateOf(false) }
    var disclosureFor by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirmAccept by remember { mutableStateOf<FamilyRequest?>(null) }

    OnResumeEffect { v2.refresh() }
    // A code already in flight (the app was closed mid-way): reopen the code step.
    LaunchedEffect(pending?.verificationId) { if (pending != null && verified == null) showVerify = true }
    LaunchedEffect(askSent) { if (askSent > 0) showAsk = false }

    fun withDisclosure(action: () -> Unit) {
        if (disclosureAccepted) action() else disclosureFor = action
    }

    notice?.let { text ->
        CalloutCard(tone = CardTone.Secondary, icon = Icons.Filled.Info, title = null, body = text.asString()) {
            TextButton(onClick = v2::clearNotice) { Text(stringResource(R.string.family_notice_ok)) }
        }
    }

    // ---- Your number ----
    SectionLabel(stringResource(R.string.family_v2_number_section))
    UrCard(tone = CardTone.Low) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            IconTile(icon = Icons.Filled.VerifiedUser, tone = if (verified != null) TileTone.Success else TileTone.Primary)
            Text(
                if (verified != null) {
                    stringResource(R.string.family_verify_verified_as, verified.numberMasked ?: verified.number)
                } else {
                    stringResource(R.string.family_verify_card_title)
                },
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
        }
        val body = when {
            !v2.available -> stringResource(R.string.family_verify_unavailable)
            verified != null -> stringResource(R.string.family_verify_verified_desc)
            (state as? IdentityState.NotVerified)?.moved == true -> stringResource(R.string.family_verify_moved)
            else -> stringResource(R.string.family_verify_desc)
        }
        Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
        if (v2.available) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                if (verified == null) {
                    TextButton(onClick = { showVerify = true }, enabled = !busy) { Text(stringResource(R.string.family_verify_button)) }
                } else {
                    TextButton(onClick = { showVerify = true }, enabled = !busy) { Text(stringResource(R.string.family_verify_change)) }
                    TextButton(onClick = { showRemove = true }, enabled = !busy) { Text(stringResource(R.string.family_verify_remove)) }
                }
            }
        }
    }

    // ---- Security key changes ----
    peers.orEmpty().values.filter { it.keyChangedMillis > 0 }.forEach { peer ->
        val name = contacts.firstOrNull { it.normalizedNumber == peer.normalizedNumber }?.displayName ?: peer.normalizedNumber
        CalloutCard(tone = CardTone.Tertiary, icon = Icons.Filled.Key, title = null, body = stringResource(R.string.family_key_changed, name)) {
            // Confirming resumes automatic in-app sends to them (paused while unconfirmed).
            TextButton(onClick = { v2.acknowledgeKeyChange(peer.normalizedNumber) }) { Text(stringResource(R.string.family_key_confirm)) }
        }
    }

    // ---- Family list ----
    val members = contacts.filter { contact ->
        ChannelSelector.hasAutomatic(ChannelSetCodec.decode(contact.channels)) ||
            qrPairings.any { it.peerNormalizedNumber == contact.normalizedNumber }
    }
    SectionLabel(stringResource(R.string.family_members_section), count = members.size.takeIf { it > 0 })
    UrCard(tone = CardTone.Low, contentPadding = PaddingValues(0.dp)) {
        if (members.isEmpty()) {
            Text(
                stringResource(R.string.family_members_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp)
            )
        }
        members.forEachIndexed { index, contact ->
            if (index > 0) ListDivider()
            val peer = peers?.get(contact.normalizedNumber)
            val status = FamilyMembers.status(
                qrPaired = qrPairings.any { it.peerNormalizedNumber == contact.normalizedNumber },
                lookedUp = verified != null && peer != null && peer.lastLookupMillis > 0,
                isAppUser = verified != null && peer?.isAppUser == true
            )
            val statusText = stringResource(
                when (status) {
                    FamilyMembers.MemberStatus.QR_PAIRED -> R.string.family_status_qr
                    FamilyMembers.MemberStatus.APP_USER -> R.string.family_status_app
                    FamilyMembers.MemberStatus.NOT_APP_USER -> R.string.family_status_not_user
                    FamilyMembers.MemberStatus.UNKNOWN ->
                        if (verified == null) R.string.family_status_unknown_unverified else R.string.family_status_unknown
                }
            )
            val label = contact.displayName ?: contact.normalizedNumber
            UrListItem(
                headline = label,
                supporting = (if (contact.displayName != null) contact.normalizedNumber + "\n" else "") + statusText,
                leading = { InitialsAvatar(label = contact.displayName) },
                onClick = onOpenLocationShare
            )
        }
    }
    Text(
        stringResource(R.string.family_members_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
    BlockButton(
        text = stringResource(R.string.family_add_member),
        icon = Icons.Filled.PersonAdd,
        enabled = !busy,
        onClick = {
            v2.clearMessage()
            showAdd = true
        }
    )
    if (v2.available) {
        BlockButton(
            text = stringResource(R.string.family_ask_to_be_added),
            icon = Icons.Filled.GroupAdd,
            tonal = true,
            enabled = !busy && verified != null,
            onClick = {
                v2.clearMessage()
                showAsk = true
            }
        )
        if (verified == null) {
            Text(
                stringResource(R.string.family_ask_needs_verify),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }
    }

    // ---- Requests ----
    val visible = requests.filter { r ->
        if (r.direction == FamilyRequest.DIR_IN) {
            r.state == FamilyRequestState.PENDING
        } else {
            r.state == FamilyRequestState.PENDING || r.state == FamilyRequestState.ACCEPTED || r.state == FamilyRequestState.EXPIRED
        }
    }
    if (verified != null && visible.isNotEmpty()) {
        SectionLabel(stringResource(R.string.family_requests_section), count = visible.size)
        visible.forEach { request ->
            RequestCard(
                request = request,
                busy = busy,
                // Always confirmed: accepting means they get this phone's location automatically.
                onAccept = { confirmAccept = request },
                onDecline = { v2.decline(request, block = false) },
                onBlock = { v2.decline(request, block = true) },
                onCancel = { v2.cancelRequest(request) }
            )
        }
    }

    // ---- Receive family alerts ----
    if (verified != null) {
        UrCard(tone = CardTone.Low, contentPadding = PaddingValues(0.dp)) {
            SwitchListItem(
                headline = stringResource(R.string.family_inbox_alerts),
                supporting = stringResource(R.string.family_inbox_alerts_desc),
                checked = inboxAlerts,
                onCheckedChange = v2::setInboxAlerts
            )
        }
    }

    // ---- Dialogs ----
    if (showVerify) {
        VerifyNumberDialog(
            pending = pending,
            busy = busy,
            message = message,
            onSendCode = v2::startVerification,
            onConfirm = { code -> v2.confirmCode(code) { showVerify = false } },
            onUseAnotherNumber = v2::cancelVerification,
            onDismiss = {
                showVerify = false
                v2.clearMessage()
            }
        )
    }
    if (showRemove) {
        UrAlertDialog(
            title = stringResource(R.string.family_verify_remove_title),
            text = stringResource(R.string.family_verify_remove_body),
            confirmLabel = stringResource(R.string.family_verify_remove_confirm),
            onConfirm = {
                showRemove = false
                v2.removeNumber()
            },
            onDismiss = { showRemove = false },
            dismissLabel = stringResource(R.string.family_cancel),
            icon = Icons.Filled.PersonRemove,
            destructive = true
        )
    }
    if (showAdd && candidate == null) {
        PersonDialog(
            title = stringResource(R.string.family_add_member),
            body = stringResource(R.string.family_add_body),
            confirmLabel = stringResource(R.string.family_add_check),
            withNote = false,
            busy = busy,
            message = message,
            onConfirm = { name, number, _ -> v2.checkMember(name, number) },
            onDismiss = {
                showAdd = false
                v2.clearMessage()
            }
        )
    }
    candidate?.let { c ->
        val who = c.name ?: c.number
        UrAlertDialog(
            title = stringResource(R.string.family_add_result_title, who),
            text = stringResource(
                when {
                    c.isAppUser -> R.string.family_add_result_app_user
                    !c.checked -> if (c.whatsAppUsable) R.string.family_add_result_unchecked_wa else R.string.family_add_result_unchecked
                    c.whatsAppUsable -> R.string.family_add_result_not_user_wa
                    else -> R.string.family_add_result_not_user
                },
                who
            ),
            confirmLabel = stringResource(R.string.family_add_confirm),
            onConfirm = {
                showAdd = false
                withDisclosure { v2.addCandidate() }
            },
            onDismiss = {
                showAdd = false
                v2.dismissCandidate()
            },
            dismissLabel = stringResource(R.string.family_cancel),
            icon = Icons.Filled.PersonAdd
        )
    }
    if (showAsk) {
        PersonDialog(
            title = stringResource(R.string.family_ask_title),
            body = stringResource(R.string.family_ask_body),
            confirmLabel = stringResource(R.string.family_ask_send),
            withNote = true,
            busy = busy,
            message = message,
            onConfirm = { name, number, note -> v2.ask(number, name, note) },
            onDismiss = {
                showAsk = false
                v2.clearMessage()
            }
        )
    }
    askBack?.let { request ->
        val who = request.peerName ?: request.peerNormalizedNumber
        UrAlertDialog(
            title = stringResource(R.string.family_ask_back_title, who),
            text = stringResource(R.string.family_ask_back_body, who),
            confirmLabel = stringResource(R.string.family_ask_back_confirm),
            onConfirm = v2::askBack,
            onDismiss = v2::dismissAskBack,
            dismissLabel = stringResource(R.string.family_ask_back_dismiss),
            icon = Icons.Filled.GroupAdd
        )
    }
    confirmAccept?.let { request ->
        val contactName = rememberContactName(request.peerNormalizedNumber)
        UrAlertDialog(
            title = stringResource(R.string.family_request_accept_confirm_title, request.peerNormalizedNumber),
            text = buildString {
                append(stringResource(R.string.family_request_accept_confirm_body, request.peerNormalizedNumber))
                if (contactName == null) {
                    append("\n\n").append(stringResource(R.string.family_request_accept_not_contact))
                    request.peerName?.let { append(' ').append(stringResource(R.string.family_request_self_named, it)) }
                }
            },
            confirmLabel = stringResource(R.string.family_request_accept_confirm),
            onConfirm = {
                confirmAccept = null
                withDisclosure { v2.accept(request) }
            },
            onDismiss = { confirmAccept = null },
            dismissLabel = stringResource(R.string.family_cancel),
            icon = Icons.Filled.PersonAdd
        )
    }
    disclosureFor?.let { action ->
        LocationDisclosureDialog(
            onContinue = {
                disclosureFor = null
                v2.acceptDisclosure()
                action()
            },
            onDecline = { disclosureFor = null }
        )
    }
}

@Composable
private fun RequestCard(
    request: FamilyRequest,
    busy: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onBlock: () -> Unit,
    onCancel: () -> Unit
) {
    val incoming = request.direction == FamilyRequest.DIR_IN
    // A name from the address book is trusted; the one in an incoming request is chosen by the
    // sender (anyone can call themselves "Mom"), so a stranger is shown by number, name marked.
    val contactName = if (incoming) rememberContactName(request.peerNormalizedNumber) else request.peerName
    val who = contactName ?: request.peerNormalizedNumber
    val selfNamed = if (incoming && contactName == null) request.peerName else null
    val selfNamedText = selfNamed?.let { stringResource(R.string.family_request_self_named, it) }
    val notContactText = stringResource(R.string.family_request_not_in_contacts)
    val line = when {
        incoming -> stringResource(R.string.family_request_in_line)
        request.state == FamilyRequestState.ACCEPTED -> stringResource(R.string.family_request_out_accepted)
        request.state == FamilyRequestState.EXPIRED -> stringResource(R.string.family_request_out_expired)
        else -> stringResource(R.string.family_request_out_pending)
    }
    UrCard(tone = if (incoming) CardTone.Primary else CardTone.Low, contentPadding = PaddingValues(0.dp)) {
        UrListItem(
            headline = who,
            supporting = buildString {
                if (contactName != null) append(request.peerNormalizedNumber).append('\n')
                if (selfNamed != null) append(selfNamedText).append('\n')
                if (incoming && contactName == null) append(notContactText).append('\n')
                append(line)
                // Their note is plain text from another person: shown as is, never linked.
                request.message?.let { append('\n').append('"').append(it).append('"') }
            },
            leading = { InitialsAvatar(label = contactName) }
        )
        if (incoming || request.state == FamilyRequestState.PENDING) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                if (incoming) {
                    TextButton(onClick = onAccept, enabled = !busy) { Text(stringResource(R.string.family_request_accept)) }
                    TextButton(onClick = onDecline, enabled = !busy) { Text(stringResource(R.string.family_request_decline)) }
                    TextButton(onClick = onBlock, enabled = !busy) { Text(stringResource(R.string.family_block)) }
                } else {
                    TextButton(onClick = onCancel, enabled = !busy) { Text(stringResource(R.string.family_request_cancel)) }
                }
            }
        }
    }
}

/** The address-book name for [number] (null for a non-contact or without Contacts permission), read off the main thread. */
@Composable
private fun rememberContactName(number: String): String? {
    val context = LocalContext.current
    val name by produceState<String?>(initialValue = null, number) {
        value = withContext(Dispatchers.IO) { runCatching { ContactLookup.displayNameFor(context, number) }.getOrNull() }
    }
    return name
}

/** Name + number (+ optional note) with a contact picker: for "Add family member" and "Ask to be added". */
@Composable
private fun PersonDialog(
    title: String,
    body: String,
    confirmLabel: String,
    withNote: Boolean,
    busy: Boolean,
    message: UiText?,
    onConfirm: (name: String, number: String, note: String?) -> Unit,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    UrAlertDialog(
        title = title,
        text = body,
        confirmLabel = confirmLabel,
        onConfirm = { if (!busy && number.isNotBlank()) onConfirm(name, number, note.takeIf { it.isNotBlank() }) },
        onDismiss = onDismiss,
        dismissLabel = stringResource(R.string.family_cancel)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PeerFields(name, number, onName = { name = it }, onNumber = { number = it }, onPicked = { n, num ->
                if (!n.isNullOrBlank()) name = n
                number = num
            })
            if (withNote) {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(FamilyPayload.MAX_MESSAGE_LENGTH) },
                    label = { Text(stringResource(R.string.family_ask_note_label)) },
                    supportingText = { Text(stringResource(R.string.family_ask_note_help)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (message != null) {
                Text(message.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.family_working), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
