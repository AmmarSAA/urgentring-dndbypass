package com.dndbypass.urgentring.locationshare.family.v2

import android.content.Context
import com.dndbypass.urgentring.R
import com.dndbypass.urgentring.backend.ApiResult
import com.dndbypass.urgentring.backend.BackendClient
import com.dndbypass.urgentring.backend.FamilyErrorCode
import com.dndbypass.urgentring.backend.FamilyRequestView
import com.dndbypass.urgentring.data.AppDatabase
import com.dndbypass.urgentring.data.ContactLookup
import com.dndbypass.urgentring.data.DebugLogger
import com.dndbypass.urgentring.data.FamilyPeer
import com.dndbypass.urgentring.data.FamilyRequest
import com.dndbypass.urgentring.data.SettingsRepository
import com.dndbypass.urgentring.locationshare.LocationFetcher
import com.dndbypass.urgentring.locationshare.channel.ChannelSetCodec
import com.dndbypass.urgentring.locationshare.channel.LocationChannelType
import com.dndbypass.urgentring.locationshare.family.FamilyAlertNotifier
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * "Add me to your family list" (app plan item 5). B (verified) asks A; A gets an in-app
 * notification and can Accept (B joins A's Location sharing list with in-app delivery: when A
 * misses a call from B, A's location goes to B's Urgent Ring), Decline or Block. The request
 * content (B's number, name and note) is end-to-end encrypted to A; the server only stores
 * who-asked-whom metadata and never tells B about a decline.
 */
object FamilyRequests {
    private val syncLock = Mutex()
    private const val DEFAULT_EXPIRY_MILLIS = 7 * 24 * 60 * 60_000L
    private const val RESOLVED_RETENTION_MILLIS = 30L * 24 * 60 * 60_000L

    const val DECISION_ACCEPT = "accept"
    const val DECISION_DECLINE = "decline"
    const val DECISION_BLOCK = "block"

    /** B asks the owner of [number] to add them. */
    suspend fun ask(context: Context, number: String, peerName: String?, note: String?): FamilyOutcome {
        val app = context.applicationContext
        val identity = FamilyIdentity.get(app)
        val me = identity.verified ?: return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.NOT_VERIFIED)
        val keys = identity.keyPair() ?: return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.KEYSTORE)
        val dao = AppDatabase.get(app).familyRequestDao()
        if (dao.byDirection(FamilyRequest.DIR_OUT).any { it.peerNormalizedNumber == number && it.state == FamilyRequestState.PENDING }) {
            return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.ALREADY_ASKED)
        }
        val peer = FamilyDirectory.get(app).lookup(listOf(number), force = true)[number]
        if (peer == null || !peer.isAppUser) return FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.NOT_APP_USER)
        val payload = FamilyPayload(
            kind = FamilyPayload.Kind.ADD_REQUEST,
            id = FamilyPayload.newId(),
            atMillis = System.currentTimeMillis(),
            from = me.number,
            to = number,
            name = SettingsRepository(app).locationSenderNameNow().takeIf { it.isNotBlank() },
            req = FamilyPayload.newId(),
            message = note?.let { FamilyPayload.sanitizeMessage(it) }?.takeIf { it.isNotEmpty() }
        )
        var created: com.dndbypass.urgentring.backend.FamilyRequestCreated? = null
        var failure: com.dndbypass.urgentring.backend.ApiError? = null
        val result = FamilyRelayClient.send(app, peer, keys, FamilyPayload.encode(payload), "rq_" + payload.req) { to, env, key ->
            BackendClient.get(app).familyCreateRequest(to, env, key).also { r ->
                if (r is ApiResult.Success) created = r.value
                if (r is ApiResult.Failure) failure = r.error
            }
        }
        val ok = created
        return when {
            result == FamilyRelayClient.Result.Sent && ok != null -> {
                val now = System.currentTimeMillis()
                dao.upsert(
                    FamilyRequest(
                        requestId = ok.requestId,
                        direction = FamilyRequest.DIR_OUT,
                        peerNormalizedNumber = number,
                        peerName = peerName,
                        message = payload.message,
                        state = FamilyRequestState.PENDING,
                        createdMillis = now,
                        expiresMillis = ok.expiresAtMillis ?: (now + DEFAULT_EXPIRY_MILLIS),
                        updatedMillis = now
                    )
                )
                // Their location alerts will come from them once they accept: treat them as known.
                FamilyDirectory.get(app).setTrust(number, FamilyPeer.TRUST_ALLOWED)
                FamilyOutcome.Ok
            }
            result == FamilyRelayClient.Result.NotAppUser -> FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.NOT_APP_USER)
            else -> FamilyOutcome.Failed(failure)
        }
    }

    /**
     * Brings local rows in line with the server (GET requests in and out). Incoming envelopes
     * are opened and checked like inbox messages; their number and name come from inside.
     */
    suspend fun sync(context: Context): Boolean = syncLock.withLock {
        val app = context.applicationContext
        val identity = FamilyIdentity.get(app)
        if (!identity.isVerified) return@withLock false
        val backend = BackendClient.get(app)
        val incoming = backend.familyListRequests(FamilyRequest.DIR_IN)
        val outgoing = backend.familyListRequests(FamilyRequest.DIR_OUT)
        if (incoming is ApiResult.Failure || outgoing is ApiResult.Failure) {
            val error = (incoming as? ApiResult.Failure ?: outgoing as ApiResult.Failure).error
            DebugLogger.log(app, "Family v2: request sync failed (${error.detail()})")
            if (error.code == FamilyErrorCode.NOT_VERIFIED) runCatching { FamilyVerification.refresh(app) }
            return@withLock false
        }
        val now = System.currentTimeMillis()
        val dao = AppDatabase.get(app).familyRequestDao()
        mergeDirection(app, dao, FamilyRequest.DIR_OUT, (outgoing as ApiResult.Success).value, now)
        mergeDirection(app, dao, FamilyRequest.DIR_IN, (incoming as ApiResult.Success).value, now)
        dao.pruneResolved(now - RESOLVED_RETENTION_MILLIS)
        identity.lastRequestSyncMillis = now
        true
    }

    private suspend fun mergeDirection(
        app: Context,
        dao: com.dndbypass.urgentring.data.FamilyRequestDao,
        direction: String,
        server: List<FamilyRequestView>,
        now: Long
    ) {
        val local = dao.byDirection(direction).associateBy { it.requestId }
        val byId = server.filter { it.dir == direction }.associateBy { it.requestId }
        for (view in byId.values) {
            val existing = local[view.requestId]
            if (existing == null) {
                // Outgoing rows unknown here (made before a reinstall) have no number: skip.
                if (direction != FamilyRequest.DIR_IN || view.state != FamilyRequestState.PENDING) continue
                val opened = openIncoming(app, view) ?: continue
                upsertIncoming(app, view.requestId, opened, view.expiresAtMillis, notify = true)
                continue
            }
            val state = FamilyRequestState.merged(existing.state, view.state, view.expiresAtMillis ?: existing.expiresMillis, now)
            if (state != existing.state) {
                dao.upsert(existing.copy(state = state, updatedMillis = now))
                if (direction == FamilyRequest.DIR_OUT && state == FamilyRequestState.ACCEPTED) {
                    FamilyAlertNotifier.showRequestAccepted(app, existing.peerName ?: existing.peerNormalizedNumber, existing.requestId)
                }
                if (direction == FamilyRequest.DIR_IN && FamilyRequestState.isTerminal(state)) {
                    FamilyAlertNotifier.cancelRequest(app, existing.requestId)
                }
            }
        }
        // Rows the server no longer lists.
        for (row in local.values) {
            if (row.requestId in byId) continue
            val state = FamilyRequestState.merged(row.state, null, row.expiresMillis, now)
            if (state != row.state) {
                dao.upsert(row.copy(state = state, updatedMillis = now))
                if (direction == FamilyRequest.DIR_IN) FamilyAlertNotifier.cancelRequest(app, row.requestId)
            }
        }
    }

    /** Opens a listed incoming request with the same checks as the inbox (key bound to the claimed number). */
    private suspend fun openIncoming(app: Context, view: FamilyRequestView): FamilyPayload? {
        val envelope = view.envelope ?: return null
        val spk = view.senderPublicKey ?: return null
        val checked = FamilyInboxHandler.openAndVerify(app, envelope, spk) ?: return null
        return checked.takeIf { it.kind == FamilyPayload.Kind.ADD_REQUEST }
    }

    /** Stores (and announces) an incoming request; nothing for a blocked number. */
    internal suspend fun upsertIncoming(app: Context, requestId: String, payload: FamilyPayload, expiresAtMillis: Long?, notify: Boolean) {
        val dao = AppDatabase.get(app).familyRequestDao()
        val peer = FamilyDirectory.get(app).find(payload.from)
        if (peer?.trust == FamilyPeer.TRUST_BLOCKED) return
        val existing = dao.find(requestId)
        if (existing != null && existing.state != FamilyRequestState.PENDING) return
        val now = System.currentTimeMillis()
        val contactName = ContactLookup.displayNameFor(app, payload.from)
        val name = contactName ?: payload.name
        dao.upsert(
            FamilyRequest(
                requestId = requestId,
                direction = FamilyRequest.DIR_IN,
                peerNormalizedNumber = payload.from,
                peerName = name,
                message = payload.message,
                state = FamilyRequestState.PENDING,
                createdMillis = existing?.createdMillis ?: now,
                expiresMillis = expiresAtMillis ?: existing?.expiresMillis ?: (now + DEFAULT_EXPIRY_MILLIS),
                updatedMillis = now
            )
        )
        if (notify && existing == null && FamilyIdentity.get(app).inboxAlertsEnabled) {
            // A stranger's self-chosen name is marked as such; a contact shows their saved name.
            val shownName = contactName ?: payload.name?.let { app.getString(R.string.family_request_self_named, it) }
            FamilyAlertNotifier.showRequest(app, requestId, shownName, payload.from, payload.message)
        }
    }

    sealed interface AcceptResult {
        data object Accepted : AcceptResult

        /** Consent / background location missing: the app must be opened to finish. */
        data object NeedsApp : AcceptResult

        data class Failed(val outcome: FamilyOutcome) : AcceptResult
    }

    /** A accepts: answer B (encrypted), then add B to the Location sharing list with in-app delivery. */
    suspend fun accept(context: Context, requestId: String, fromApp: Boolean): AcceptResult {
        val app = context.applicationContext
        val settings = SettingsRepository(app)
        if (!fromApp && (!settings.locationDisclosureAcceptedNow() || !LocationFetcher.hasBackgroundLocationPermission(app))) {
            return AcceptResult.NeedsApp
        }
        val identity = FamilyIdentity.get(app)
        val me = identity.verified ?: return AcceptResult.Failed(FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.NOT_VERIFIED))
        val keys = identity.keyPair() ?: return AcceptResult.Failed(FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.KEYSTORE))
        val dao = AppDatabase.get(app).familyRequestDao()
        val row = dao.find(requestId) ?: return AcceptResult.Failed(FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.NOT_APP_USER))
        val peer = FamilyDirectory.get(app).find(row.peerNormalizedNumber)
            ?.takeIf { it.isAppUser }
            ?: FamilyDirectory.get(app).lookup(listOf(row.peerNormalizedNumber), force = true)[row.peerNormalizedNumber]
        if (peer == null || !peer.isAppUser) return AcceptResult.Failed(FamilyOutcome.Failed(null, FamilyOutcome.LocalReason.NOT_APP_USER))
        val payload = FamilyPayload(
            kind = FamilyPayload.Kind.ADD_RESPONSE,
            id = FamilyPayload.newId(),
            atMillis = System.currentTimeMillis(),
            from = me.number,
            to = row.peerNormalizedNumber,
            name = settings.locationSenderNameNow().takeIf { it.isNotBlank() },
            req = requestId,
            decision = FamilyPayload.DECISION_ACCEPT
        )
        var failure: com.dndbypass.urgentring.backend.ApiError? = null
        val result = FamilyRelayClient.send(app, peer, keys, FamilyPayload.encode(payload), "unused") { _, env, _ ->
            BackendClient.get(app).familyRespondRequest(requestId, DECISION_ACCEPT, env).also { r ->
                if (r is ApiResult.Failure) failure = r.error
            }
        }
        var answered = result == FamilyRelayClient.Result.Sent
        if (!answered && failure?.code == FamilyErrorCode.CONFLICT) {
            // Not pending any more: possibly our own earlier try went through and only its answer
            // was lost (the network retry then sees 409). The server's list says which.
            runCatching { sync(app) }
            answered = dao.find(requestId)?.state == FamilyRequestState.ACCEPTED
        }
        if (!answered) {
            if (failure?.code == FamilyErrorCode.CONFLICT || failure?.code == FamilyErrorCode.NOT_FOUND) {
                dao.setState(requestId, FamilyRequestState.EXPIRED, System.currentTimeMillis())
                FamilyAlertNotifier.cancelRequest(app, requestId)
            }
            return AcceptResult.Failed(FamilyOutcome.Failed(failure))
        }
        dao.setState(requestId, FamilyRequestState.ACCEPTED, System.currentTimeMillis())
        FamilyAlertNotifier.cancelRequest(app, requestId)
        FamilyDirectory.get(app).setTrust(row.peerNormalizedNumber, FamilyPeer.TRUST_ALLOWED)
        // Only an address-book name is used as their name in the list: the name in a request is
        // chosen by the sender (a stranger could call themselves "Mom").
        addToSharingList(app, row.peerNormalizedNumber, ContactLookup.displayNameFor(app, row.peerNormalizedNumber))
        DebugLogger.log(app, "Family v2: request accepted — added to the Location sharing list")
        return AcceptResult.Accepted
    }

    /**
     * Adds them with in-app delivery (existing channels kept). The master switch is turned on
     * only if the list was otherwise empty, as for a QR pairing.
     */
    internal suspend fun addToSharingList(
        app: Context,
        number: String,
        name: String?,
        channels: (Set<LocationChannelType>?) -> Set<LocationChannelType> = FamilyMembers::acceptedChannels
    ) {
        val contactDao = AppDatabase.get(app).locationShareContactDao()
        val existing = contactDao.find(number)
        val noOtherCallers = contactDao.count() == 0 || (contactDao.count() == 1 && existing != null)
        val updated = channels(existing?.let { ChannelSetCodec.decode(it.channels) })
        contactDao.insertOrKeep(number, name?.takeIf { it.isNotBlank() })
        contactDao.setChannels(number, ChannelSetCodec.encode(updated))
        val settings = SettingsRepository(app)
        if (noOtherCallers && !settings.locationShareEnabledNow()) settings.setLocationShareEnabled(true)
    }

    suspend fun decline(context: Context, requestId: String, block: Boolean): FamilyOutcome {
        val app = context.applicationContext
        val dao = AppDatabase.get(app).familyRequestDao()
        val row = dao.find(requestId)
        val decision = if (block) DECISION_BLOCK else DECISION_DECLINE
        val r = BackendClient.get(app).familyRespondRequest(requestId, decision, null)
        val gone = r is ApiResult.Failure && (r.error.code == FamilyErrorCode.CONFLICT || r.error.code == FamilyErrorCode.NOT_FOUND)
        if (r is ApiResult.Failure && !gone) return FamilyOutcome.Failed(r.error)
        val now = System.currentTimeMillis()
        dao.setState(requestId, if (block) FamilyRequestState.BLOCKED else if (gone) FamilyRequestState.EXPIRED else FamilyRequestState.DECLINED, now)
        FamilyAlertNotifier.cancelRequest(app, requestId)
        if (block && row != null) {
            FamilyDirectory.get(app).setTrust(row.peerNormalizedNumber, FamilyPeer.TRUST_BLOCKED)
            // The server block is keyed by number, so it also holds if they verify again.
            if (gone) runCatching { BackendClient.get(app).familyBlock(row.peerNormalizedNumber) }
        }
        return FamilyOutcome.Ok
    }

    suspend fun cancel(context: Context, requestId: String): FamilyOutcome {
        val app = context.applicationContext
        val r = BackendClient.get(app).familyCancelRequest(requestId)
        val gone = r is ApiResult.Failure && (r.error.code == FamilyErrorCode.CONFLICT || r.error.code == FamilyErrorCode.NOT_FOUND)
        if (r is ApiResult.Failure && !gone) return FamilyOutcome.Failed(r.error)
        AppDatabase.get(app).familyRequestDao().setState(requestId, FamilyRequestState.CANCELLED, System.currentTimeMillis())
        return FamilyOutcome.Ok
    }

    /** Blocks a verified sender by number (from a quiet location notification): server and local. */
    suspend fun blockNumber(context: Context, number: String): FamilyOutcome {
        val app = context.applicationContext
        FamilyDirectory.get(app).setTrust(number, FamilyPeer.TRUST_BLOCKED)
        return when (val r = BackendClient.get(app).familyBlock(number)) {
            is ApiResult.Success -> FamilyOutcome.Ok
            is ApiResult.Failure -> FamilyOutcome.Failed(r.error)
        }
    }

    suspend fun unblockNumber(context: Context, number: String): FamilyOutcome {
        val app = context.applicationContext
        FamilyDirectory.get(app).setTrust(number, FamilyPeer.TRUST_UNKNOWN)
        return when (val r = BackendClient.get(app).familyUnblock(number)) {
            is ApiResult.Success -> FamilyOutcome.Ok
            is ApiResult.Failure -> FamilyOutcome.Failed(r.error)
        }
    }

    /** An incoming "accept": mark my outgoing request and tell the user. */
    internal suspend fun onAccepted(app: Context, payload: FamilyPayload, requestIdHint: String?) {
        val dao = AppDatabase.get(app).familyRequestDao()
        val row = FamilyRequestState.answeredBy(
            dao.byDirection(FamilyRequest.DIR_OUT),
            payload.from,
            requestIdHint,
            number = { it.peerNormalizedNumber },
            id = { it.requestId },
            state = { it.state }
        ) ?: return
        dao.setState(row.requestId, FamilyRequestState.ACCEPTED, System.currentTimeMillis())
        FamilyDirectory.get(app).setTrust(payload.from, FamilyPeer.TRUST_ALLOWED)
        if (FamilyIdentity.get(app).inboxAlertsEnabled) {
            FamilyAlertNotifier.showRequestAccepted(app, row.peerName ?: ContactLookup.displayNameFor(app, payload.from) ?: payload.from, row.requestId)
        }
    }
}
