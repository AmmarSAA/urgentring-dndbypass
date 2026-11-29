# App plan: MIUI fixes, always-full-screen alert, missed WhatsApp calls, Family v2

Status: plan, not built. Branch `feature/v0.3.0`. Server contract: [`../backend/FAMILY_V2.md`](../backend/FAMILY_V2.md).
Paths below are relative to `app/src/main/java/com/dndbypass/urgentring/` unless they say otherwise.
Every user-visible string goes in `res/values/strings.xml`. Suggested keys are given in `code`.

Build order (each step builds and tests on its own): **1 → 2 → 3 → 4 → 5**. Items 1 and 2 are
independent of the backend. Item 3 only needs the existing pipeline. Items 4 and 5 need the v2
backend.

---

## Item 1: Xiaomi / MIUI / HyperOS: listener blocked by Autostart

On the Redmi, `AutoStartManagerService: Reject service ... WhatsAppCallListener` blocked the
binding until MIUI app-op 10008 (Autostart) was allowed. Android has no API to request it.

### 1.1 New `permissions/OemCompat.kt`

```kotlin
object OemCompat {
    /** Pure, for tests. */
    fun isXiaomiFamily(manufacturer: String?, brand: String?): Boolean =
        listOf(manufacturer, brand).any { it?.lowercase() in setOf("xiaomi", "redmi", "poco") }
    fun isXiaomiFamily(): Boolean = isXiaomiFamily(Build.MANUFACTURER, Build.BRAND)

    enum class OpState { ALLOWED, DENIED, UNKNOWN }
    const val OP_AUTO_START = 10008
    const val OP_SHOW_WHEN_LOCKED = 10020
    const val OP_BACKGROUND_START_ACTIVITY = 10021

    /** Best effort: hidden AppOpsManager.checkOpNoThrow(int, int, String) by reflection. Any failure is UNKNOWN. */
    fun miuiOp(context: Context, op: Int): OpState

    /** In order of preference; callers use launchFirstAvailable (ActivityNotFound / SecurityException → next). */
    fun autostartIntents(context: Context): List<() -> Intent>
    fun backgroundPopupIntents(context: Context): List<() -> Intent>
}
```

Autostart page, tried in this order:
1. `ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")`
2. `Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT)`
3. `ComponentName("com.miui.securitycenter", "com.miui.appmanager.ApplicationsDetailsActivity")`
   with `putExtra("package_name", pkg)` and `putExtra("package_label", appLabel)` (MIUI's
   own app-info page, which has an Autostart switch)
4. `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` with `package:` URI

"Display pop-up windows while running in the background" and "Show on Lock screen", tried in
this order:
1. `ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")`
   with `putExtra("extra_pkgname", pkg)`. This is the existing
   `PermissionsHelper.miuiPermissionEditorIntent`, moved here and delegated.
2. `Intent("miui.intent.action.APP_PERM_EDITOR")` with `putExtra("extra_pkgname", pkg)`
3. `ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity")`
   with `extra_pkgname`
4. App details

`miuiOp`: `AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.java, Int::class.java, String::class.java)`.
`MODE_ALLOWED` (0) means ALLOWED, `MODE_IGNORED` / `MODE_ERRORED` (1/2) mean DENIED, and
anything else (including `NoSuchMethodException` or a hidden-API block) means UNKNOWN. This
never throws.

### 1.2 `ui/common/PermissionRow.kt`

Add `PermissionState.Unverified` (an amber "Check" chip: "Android can't check this; open it and
make sure it's on"). In `PermissionsScreen.SetupItem.done`, `Unverified` counts as done only
once the user has confirmed it (see below).

### 1.3 `ui/permissions/PermissionsScreen.kt`: new rows when `OemCompat.isXiaomiFamily()`

| Row | Importance | State | Action |
| --- | --- | --- | --- |
| **Autostart** (`perm_miui_autostart_title` / `_desc`: "Xiaomi stops Urgent Ring's background parts, including WhatsApp call detection and family alerts, unless Autostart is on.") | Required if WhatsApp calls are on or family listening is needed, else Recommended | `miuiOp(OP_AUTO_START)`: ALLOWED → Granted, DENIED → Missing, UNKNOWN → Unverified, or Granted if `miuiAutostartConfirmed` | `launchFirstAvailable(autostartIntents)`; on return, `WhatsAppCallListener.rebindIfNeeded` |
| **Pop-up windows and lock screen** (`perm_miui_popup_title` / `_desc`: "Turn on 'Display pop-up windows while running in the background' and 'Show on Lock screen' so the urgent call screen can open over other apps.") | Required while "Full-screen urgent alert" is on, else NotNeeded | Granted only if both ops 10021 and 10020 are ALLOWED; Missing if either is DENIED; else Unverified, or Granted if `miuiPopupConfirmed` | `launchFirstAvailable(backgroundPopupIntents)` |

For Unverified rows, a small `TextButton` labelled "It's on" (`perm_unverified_confirm`) sets
the matching flag in Settings. The existing OEM `CalloutCard` stays, but only for non-Xiaomi
phones. On Xiaomi the rows above replace it.

### 1.4 Listener health: `screening/VoipCallTracker.kt` and the new `screening/ListenerHealth.kt`

- Replace `@Volatile var listenerConnected` with
  `val listenerState: StateFlow<ListenerState>`, where
  `ListenerState(connected: Boolean, changedAtElapsed: Long, lastRebindRequestElapsed: Long)`.
  Keep a `listenerConnected` getter for existing callers.
- New pure `ListenerHealth.shouldWarn(enabled, accessGranted, connected, nowElapsed, lastRebindElapsed, processStartElapsed, graceMs = 5_000)`.
  It is true when the switch is on, access is granted, the listener is **not** connected, and
  more than 5 s have passed since `max(lastRebindElapsed, processStartElapsed)`.

### 1.5 `screening/WhatsAppCallListener.kt` rebind

- `requestRebind()` records `lastRebindRequestElapsed`.
- New `forceRebind(context)`. Use it only when `requestRebind` didn't connect within 10 s, and
  at most once per 5 min. It toggles the listener component with
  `setComponentEnabledSetting(DISABLED, DONT_KILL_APP)` followed by `ENABLED`. That makes
  NotificationManagerService rebind it, which is a known workaround for OEM kills. Log it with
  DebugLogger.
- `rebindIfNeeded()` calls `requestRebind`. A coroutine checks again after 10 s and calls
  `forceRebind` if still disconnected.

### 1.6 Rebind on process start, boot and app update

- `UrgentRingApplication.onCreate`: `AppCoroutineScope.io.launch { delay(1_500); WhatsAppCallListener.rebindIfNeeded(app, settings.whatsAppCallsEnabled.first()) }`.
  Also record `processStartElapsed` for `ListenerHealth`.
- `locationshare/family/FamilyPollWorker.kt` → `FamilyBootReceiver` (it already gets
  `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`): also call
  `WhatsAppCallListener.rebindIfNeeded(...)`. Keep the class name, so `AndroidManifest.xml`
  doesn't change. Update its KDoc ("Restarts background parts…").

### 1.7 Home warning: `ui/dashboard/DashboardViewModel.kt` and `HomeComponents.kt`

- The ViewModel exposes `whatsAppListenerStopped: StateFlow<Boolean>`. It combines
  `whatsAppCallsEnabled`, `VoipCallTracker.listenerState` and a 1 s ticker, which runs only for
  15 s after each resume, through `ListenerHealth.shouldWarn`.
- `WhatsAppCallsRow(..., listenerStopped: Boolean, onFix: () -> Unit)`: when access is granted
  but the listener has stopped, show an amber row "WhatsApp calls aren't being detected: your
  phone stopped Urgent Ring in the background." (`whatsapp_listener_stopped`) with a **Fix**
  button (`whatsapp_listener_fix`).
- `onFix`: on Xiaomi, `launchFirstAvailable(autostartIntents)`; otherwise the battery
  optimization intent chain. On return, `rebindIfNeeded`.
- Hero tone: `listenerStopped` counts like `whatsAppNeedsAccess` (Attention, part of
  `missingCount`).

### Item 1 tests (JVM)

- `OemCompatTest`: Xiaomi, Redmi, POCO in any case give true; Samsung, Pixel or null give false.
- `ListenerHealthTest`: no warning within the grace period; a warning after it; none when the
  switch is off or access is missing; the newest rebind request resets the grace period.

---

## Item 2: full-screen alert always, unless the user turns it off

On the unlocked Redmi the log said `Direct startActivity worked=true`, but MIUI dropped the
background start and only the heads-up notification showed. Android 10+ lets an app start
activities from the background when the user granted **SYSTEM_ALERT_WINDOW**. On Android 15+
(targetSdk 36) the app must also **have a visible overlay window** at that moment.

### 2.1 Manifest and settings

- `AndroidManifest.xml`: `<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />`
  with a comment explaining the background-start exemption.
- `data/SettingsRepository.kt`: `fullScreenAlertEnabled` (`full_screen_alert`, default
  **true**), plus `miuiAutostartConfirmed`, `miuiPopupConfirmed` (both default false).
- `permissions/PermissionsHelper.kt`: `canDrawOverlays(ctx) = Settings.canDrawOverlays(ctx)`;
  `overlaySettingsIntents(ctx)` = `ACTION_MANAGE_OVERLAY_PERMISSION` with `package:` URI, then
  without data, then app details.

### 2.2 New pure `screening/AlertPresentation.kt`

```kotlin
data class PresentationPlan(
    val preOverlayBanner: Boolean,   // API 35+ && canOverlay: a visible overlay before startActivity
    val directStart: Boolean,        // startActivity(IncomingUrgentCallActivity)
    val fullScreenNotification: Boolean, // FSI notification (fallback; also the lock-screen path)
    val overlayFallback: Boolean,    // full-screen overlay window if the activity isn't resumed in time
    val headsUpOnly: Boolean
)
fun plan(fullScreenSetting: Boolean, userInCall: Boolean, canOverlay: Boolean, canFsi: Boolean, sdk: Int): PresentationPlan
```

| Case | Plan |
| --- | --- |
| `userInCall` | Unchanged: in-call beep and heads-up notice only, never full screen over the call UI |
| Setting off | `fullScreenNotification` (the system shows it full screen when locked and heads-up when unlocked), no direct start or overlay. This is today's behaviour without the direct start. |
| Setting on | `directStart` + `fullScreenNotification` (if `canFsi`) + `preOverlayBanner` (API ≥ 35 && `canOverlay`) + `overlayFallback` (`canOverlay`) |

### 2.3 New `screening/UrgentCallOverlay.kt`

- A `WindowManager` host with `TYPE_APPLICATION_OVERLAY` that holds a `ComposeView`. It needs
  its own `OverlayLifecycleOwner` (a `LifecycleRegistry`, a `SavedStateRegistryController`, and
  `setViewTreeLifecycleOwner` / `setViewTreeSavedStateRegistryOwner` on the view).
- `showBanner(alert)`: a 56 dp top bar "Urgent call from X" (the visible overlay Android 15
  needs). Not focusable.
- `showFullScreen(alert)`: `MATCH_PARENT`, `FLAG_LAYOUT_IN_SCREEN`, and `FLAG_TURN_SCREEN_ON`
  only if the screen is off. It reuses `IncomingCallScreen` from
  `IncomingUrgentCallActivity.kt` (change it from `private` to `internal`), with the same
  answer, decline and silence handlers. The handlers move to a small `UrgentCallActions` object
  that both the activity and the overlay call: `answer(alert)`, `decline(alert)`,
  `silence(alert)`. SIM uses `TelecomManager.acceptRingingCall` / `endCall`. WhatsApp uses
  `VoipCallTracker`. Starting another app's PendingIntent from a visible overlay is allowed with
  SAW.
- It collects `AlertController.activeAlert` and calls `dismiss()` when the alert ends or its id
  changes. It is always removed in `dismiss()`, with `removeViewImmediate` inside `runCatching`.
- An overlay can't draw over the keyguard. When the phone is locked, the FSI notification and
  the activity's `setShowWhenLocked` cover it.

### 2.4 `screening/IncomingUrgentCallActivity.kt`

- `onResume` calls `AlertUiState.markResumed(alertId)` and `onPause` calls
  `AlertUiState.markPaused()`, where `object AlertUiState { val resumedAlertId: StateFlow<Long?> }`.
- When it resumes it tells the overlay to remove the banner.
- WhatsApp answer and decline call `VoipCallTracker.markInteracted(key)` (item 3) before they
  fire WhatsApp's intents.

### 2.5 `screening/FullScreenCallNotifier.kt`

`show(alert: UrgentAlert, fullScreenSetting: Boolean)`. The signature changes and the alert id
is needed.
1. `val plan = AlertPresentation.plan(...)`
2. `if (plan.preOverlayBanner) overlay.showBanner(alert)`
3. `if (plan.directStart) startActivity(...)`
4. If `plan.fullScreenNotification || plan.headsUpOnly`: post the existing notification, which
   keeps its FSI.
5. If `plan.overlayFallback`: launch in `AppCoroutineScope.io`: `delay(1_500)`. If the alert is
   still active, `AlertUiState.resumedAlertId != alert.id`, the keyguard isn't locked and the
   screen is interactive, then `overlay.showFullScreen(alert)` on the main thread and log
   "Call screen blocked by the system — showing overlay". Otherwise remove the banner after a
   resume, or at the latest after 5 s.
6. `dismiss()` also dismisses the overlay.

Return value: shown = any path succeeded.

### 2.6 `screening/AlertController.kt`

`startUrgentAlert(..., fullScreen: Boolean = true)` is passed through to `notifier.show`. The
callers already run in suspend code and read the setting first:
`UrgentCallScreeningService.startUrgentAlert` and `WhatsAppCallListener.handleIncomingCall`
(`settingsRepository.fullScreenAlertEnabled.first()`).

### 2.7 Setup check: `ui/permissions/PermissionsScreen.kt`

- New card at the top, "Alert style": a switch "Full-screen urgent alert"
  (`alert_fullscreen_title`). Supporting text: "Shows the urgent call screen over whatever you
  are doing, like a real incoming call. Off: a notification at the top of the screen instead."
  (`alert_fullscreen_desc`)
- New row **Display over other apps** (`perm_overlay_title` / `_desc`: "Lets the urgent call
  screen open even while you are using another app. Urgent Ring draws over other apps only
  while an urgent call is ringing."). Required when the setting is on, NotNeeded when off.
  State: `canDrawOverlays`. Action: `overlaySettingsIntents`.
- The existing **Full-screen notifications** row (API 34+) becomes Required when the setting is
  on (it stays Recommended when off).
- The MIUI pop-up row from 1.3.
- `ui/onboarding/OnboardingScreen.kt`: add an overlay step after the full-screen step
  (`g1_onb_overlay_title` / `_desc` / `_hint`), shown only while it isn't granted.
- Dashboard hero: Attention when the setting is on and the overlay permission is missing
  (it counts in `missingCount`).

### Item 2 tests (JVM)

`AlertPresentationTest`, the whole matrix: in call, setting off, setting on with and without
overlay permission, with and without FSI permission, API 34, 35 and 36. Never full screen while
`userInCall`. Setting off never gives `directStart` or overlays.

---

## Item 3: missed WhatsApp calls send the location too, for family numbers only

"Family" means a number in the Location sharing list whose channels include at least one
**automatic** channel (`ChannelSelector.hasAutomatic`). Contacts that accepted an add-request
(item 5) are added to that list, so they count too. It uses the same `AutoLocationWorker`
pipeline, with the same consent, rate limits (1 per caller and channel every 15 min, shared
with SIM misses), the minimum ring time (15 s), the notice-off rule and the too-late rule.

### 3.1 Missed-call state machine: new pure `screening/WhatsAppMissedCallLogic.kt`

```
                 NEW_INCOMING_CALL (record startElapsed, startWall, hints, userInCallAtStart)
                         |
                      RINGING --UPDATE_RINGING--> RINGING
                         |
   +---------------------+-----------------------------+-------------------------+-------------------+
   | STOP_ALL (call in   | removed / replaced by a     | user tapped Answer or   | listener lost it  |
   | progress on ANY key)| non-call (STOP_THIS_CALL)   | Decline on our screen   | (reconnect gap,   |
   v                     v                             v                         | disconnect)       |
 ANSWERED            ENDED_PENDING (grace 3 s)      INTERACTED                LISTENER_GAP
 (no miss)             |   in-progress call seen    (no miss)                 (no miss: we didn't
                       |   during grace, or audio                              see how it ended)
                       |   mode IN_COMMUNICATION at
                       |   grace end -> ANSWERED
                       v
                    MISSED(kind = userInCallAtStart ? UNCERTAIN_WAITING_CALL : MISSED,
                           ringMillis = endedElapsed - startElapsed)
```

```kotlin
enum class EndCause { REMOVED, REPLACED_BY_NON_CALL, IN_PROGRESS, INTERACTED, LISTENER_GAP }
sealed interface MissVerdict { data class Missed(val kind: MissKind, val ringMillis: Long) : MissVerdict; data class NotMissed(val reason: String) : MissVerdict }
fun verdict(call: TrackedCall, cause: EndCause, endedElapsed: Long, inProgressSeenInGrace: Boolean, inCommunicationAtGraceEnd: Boolean): MissVerdict
```

- Conservative by design: any sign of a call in progress (on any WhatsApp key, answered on a
  linked device included) cancels the miss for **every** call being tracked.
- As with SIM, declining from WhatsApp's own screen can't be told apart from a miss, so it
  counts as one. Declining or answering from **Urgent Ring's** screen never counts.
- `ringMillis < 15 s` is not filtered here. `ChannelSelector` turns it into `SHORT_RING`, so
  the Activity log shows why nothing was sent.

### 3.2 Matching the caller to a family number: also in `WhatsAppMissedCallLogic.kt`

```kotlin
data class VoipCandidates(val numbers: List<String>, val viaContactName: Boolean, val nameUnambiguous: Boolean, val isPushName: Boolean)
fun pickFamilyNumber(c: VoipCandidates, familyNumbers: Set<String>): String?
```

Numbers come, as today, from the WhatsApp JID, a Person `tel:` or contacts URI, a title that is
a phone number, and a single-contact name match. A `"~"` push name is **never** looked up by
name, though an exact JID number on the same notification still counts: the id *is* the account
number. A name-derived number is used only when exactly one contact has that name. Exactly one
distinct family number must be among the candidates; with zero or two or more, the result is
null and the reason is logged without names.

### 3.3 `data/VoipCallerResolver.kt`

Add `suspend fun resolveCandidates(hints): VoipCandidates`, built on the existing
`candidateNumbers` / `mayMatchContactByName` / `isUnambiguous`. `resolve()` stays as it is.

### 3.4 `screening/VoipCallTracker.kt`

Store `TrackedCall(intents, startedElapsed, startedWallMillis, hints: VoipCallerHints, userInCallAtStart: Boolean, interacted: Boolean)`
instead of only the intents. Add `markInteracted(key)`, `markAllInProgress()` (it returns and
removes all of them as ANSWERED), and `end(key): TrackedCall?`. `retainOnly` returns the dropped
`TrackedCall`s as LISTENER_GAP. Still in memory only.

### 3.5 `screening/WhatsAppCallListener.kt`

- `NEW_INCOMING_CALL`: pass the hints, `userInCall`, and the elapsed and wall clocks to the
  tracker. This is recorded even when the master ring-through switch is off.
  `handleIncomingCall`'s early return stays only for the alert.
- `STOP_ALL_WHATSAPP_ALERTS`: `tracker.markAllInProgress()`, plus a flag for grace windows that
  are still open.
- `STOP_THIS_CALL` and `onNotificationRemoved` for a tracked key: `end(key)`, then
  `WhatsAppMissedCallHandler.onEnded(call, cause)`, which waits out the 3 s grace on
  `AppCoroutineScope.io`. At the end of the grace it checks the in-progress flag and
  `AudioManager.mode == MODE_IN_COMMUNICATION`.
- `onListenerConnected` `retainOnly` and `onListenerDisconnected`: LISTENER_GAP (no miss).
- Replace the KDoc sentence "Missed-call location sharing stays SIM-only: it is never started
  from here." with: "A WhatsApp call that rang and ended unanswered (see
  WhatsAppMissedCallLogic) from a number in the Location sharing list with an automatic
  channel starts the same AutoLocationWorker as a missed SIM call, when 'Also after missed
  WhatsApp calls' is on." Also change "nothing leaves the phone" to say a family location may
  be sent.

### 3.6 New `screening/WhatsAppMissedCallHandler.kt`

On `MissVerdict.Missed`:
1. Stop unless `locationShareEnabledNow()` and `locationShareWhatsAppCalls.first()` are both on.
2. `candidates = resolver.resolveCandidates(call.hints)`, `family = contactDao.all()`, keeping
   only contacts where `hasAutomatic(decode(channels))`.
3. `number = pickFamilyNumber(candidates, family)`. If null, stop.
4. `AutoLocationWorker.enqueue(Input(callKey = "wa:$number@${call.startedWallMillis}", normalizedNumber = number, replyNumber = number, subscriptionId = null, kind, ringMillis, missedAtMillis = now, source = CallSource.WHATSAPP))`.

### 3.7 `locationshare/AutoLocationWorker.kt` and `LocationShareManager.kt`

- `Input.source` (`KEY_SOURCE`, missing means `SIM`, so work queued by older builds still
  parses).
- `onMissedCall(..., source)`. For WhatsApp, the tap-to-send prompt title is "Missed WhatsApp
  call from %s" (`location_prompt_title_whatsapp`), and the WhatsApp composer comes first when
  it is enabled. The send notices stay the same. The plaintext `kind=loc` payload carries
  `call: "whatsapp"` (item 4).
- Activity log: `callKey` starts with `wa:`, so `ActivityLogViewModel` shows a "WhatsApp call"
  tag (`activity_log_source_whatsapp`). No migration needed.

### 3.8 Settings, UI and disclosures

- `SettingsRepository.locationShareWhatsAppCalls` (`location_share_whatsapp_calls`, default
  true).
- `ui/locationshare/LocationShareScreen.kt` / `LocationShareSections.kt`: a switch "Also after
  missed WhatsApp calls" (`location_share_whatsapp_calls_title` / `_desc`). It is disabled with
  the hint "Turn on WhatsApp calls on Home first" (`location_share_whatsapp_calls_needs_listener`)
  while WhatsApp ring-through or Notification access is off, because the listener only runs
  then.
- `ui/locationshare/LocationDisclosureDialog.kt`: the text now covers missed WhatsApp calls and
  in-app delivery through the Urgent Ring server directory (item 4). Bump
  `SettingsRepository.LOCATION_DISCLOSURE_VERSION` from 2 to **3**. Users who accepted v2 get
  `CONSENT_OUTDATED` for automatic channels until they accept again (the existing mechanism),
  and tap-to-send keeps working.
- `ui/whatsapp/WhatsAppDisclosureDialog.kt`: add "If you share your location with family, a
  missed WhatsApp call from one of them can also send them your location." (`whatsapp_disclosure_location_line`)

### Item 3 tests (JVM)

- `WhatsAppMissedCallLogicTest`: ring then removed with no in-progress → Missed with
  `ringMillis`; an in-progress post during the grace → NotMissed; in-progress on another key →
  NotMissed for all; INTERACTED → NotMissed; LISTENER_GAP → NotMissed; user already in a call
  at start → UNCERTAIN_WAITING_CALL; replaced by a non-call → same as removed;
  `IN_COMMUNICATION` at grace end → NotMissed.
- `pickFamilyNumber`: JID match; a push name with no JID → null; a push name with a JID in the
  list → that number; an ambiguous name → null; two family numbers → null; a non-family number
  → null.
- `AutoLocationWorker.Input` round-trip with `source`, and old `Data` without `source` → SIM.
- `ChannelSelector` with WhatsApp input: unchanged rules (SHORT_RING, UNCERTAIN_MISS, and so
  on).

---

## Item 4: Family v2: verified numbers and in-app end-to-end-encrypted delivery (QR optional)

### 4.1 Dependency: `app/build.gradle.kts`

`implementation("com.google.crypto.tink:tink-android:1.15.0")`, only for
`com.google.crypto.tink.subtle.X25519` (key generation, `publicFromPrivate`,
`computeSharedSecret`). That class is pure Java, works on minSdk 29, and can be used in JVM unit
tests. The platform `XDH` KeyAgreement isn't available on every supported API level. HKDF is
`javax.crypto.Mac` HmacSHA256 (written by hand, about 20 lines) and AES-GCM is `javax.crypto`,
as `FamilyCrypto` already does.

### 4.2 New package `locationshare/family/v2/`

| File | Contents |
| --- | --- |
| `FamilyEnvelope.kt` (pure) | `keyId(pub)`, `seal(senderPriv, senderPub, recipientPub, plaintext, random)`, `parseHeader(b64)`, `open(recipientPriv, recipientPub, env, senderPubFor: (keyId) -> ByteArray?)` as in FAMILY_V2.md section 6. Returns null (never throws) on bad input, a wrong version or suite, all-zero DH, or a failed tag. |
| `FamilyPayload.kt` (pure, `org.json`) | `kind` loc / addreq / addresp, `id`, `at`, `from`, `to`, `name`, `loc`, `call`, `req`, `msg`, `decision`; padding to 256 bytes; strict decode (length caps, ranges as in `FamilyMessage.decode`) |
| `FamilyIdentity.kt` | The X25519 key pair; the private key wrapped with an Android Keystore AES-256-GCM key (alias `urgentring_family_identity`), stored in its own SharedPreferences file `family_identity` (app backup is already off); `verifiedNumber`, `keyId`, `inboxServer`, `inboxTopic`, `lastInboxSeconds`, `inboxAlertsEnabled`; `StateFlow<IdentityState>` (NotVerified / Pending(verificationId, number, expiresAt) / Verified / Moved). It never logs keys. |
| `FamilyVerification.kt` | `start(number)` → `POST /v1/family/verify/start`; `confirm(code)`, which generates a fresh key pair **for each confirm** and calls `POST /verify/confirm`, then saves and calls `FamilyListener.sync`; `remove()` → `DELETE /v1/family/me` and wipes the identity, `family_peers` and `family_requests` |
| `FamilyDirectory.kt` | `lookup(numbers)` with the Room cache `family_peers`: positive results fresh for 24 h, negative results for 24 h. `peerFor(number, maxAge, timeoutMs = 3_000)` returns the cached entry when the network is slow. Pinning and key-change detection. At most 20 numbers per call and only numbers the user chose (list contacts, a number being added, a sender being checked). **It never uploads the address book.** |
| `FamilyRelayClient.kt` | `sendLocation(peer, fix, senderName, callSource, idempotencyKey)`: seal, then `POST /v1/family/relay`. On `409 key_mismatch (recipient)`: look up once more and retry once. On `(sender)`: call `GET /family/me` and stop. |
| `FamilyInboxHandler.kt` | See 4.5 |
| `FamilyRequests.kt` | Item 5 |

### 4.3 Room migration 6 → 7: `data/AppDatabase.kt`, `version = 7`

```sql
CREATE TABLE IF NOT EXISTS `family_peers` (
  `normalizedNumber` TEXT NOT NULL, `status` TEXT NOT NULL,          -- 'app_user' | 'not_user'
  `keyId` TEXT, `publicKeyB64` TEXT, `pinnedMillis` INTEGER NOT NULL DEFAULT 0,
  `keyChangedMillis` INTEGER NOT NULL DEFAULT 0, `lastLookupMillis` INTEGER NOT NULL,
  `trust` TEXT NOT NULL DEFAULT 'unknown',                            -- 'unknown' | 'allowed' | 'blocked'
  `lastPeerSentAtMillis` INTEGER NOT NULL DEFAULT 0, `recentIds` TEXT NOT NULL DEFAULT '',
  PRIMARY KEY(`normalizedNumber`));
CREATE INDEX IF NOT EXISTS `index_family_peers_keyId` ON `family_peers` (`keyId`);
CREATE TABLE IF NOT EXISTS `family_requests` (
  `requestId` TEXT NOT NULL, `direction` TEXT NOT NULL,              -- 'in' | 'out'
  `peerNormalizedNumber` TEXT NOT NULL, `peerName` TEXT, `message` TEXT,
  `state` TEXT NOT NULL, `createdMillis` INTEGER NOT NULL, `expiresMillis` INTEGER NOT NULL,
  `updatedMillis` INTEGER NOT NULL, PRIMARY KEY(`requestId`));
CREATE INDEX IF NOT EXISTS `index_family_requests_peer` ON `family_requests` (`peerNormalizedNumber`, `direction`);
```

New entities `FamilyPeer` and `FamilyRequest` with their DAOs (`toString` without keys). Export
schema 7 in `app/schemas`. `LocationShareContact` and `FamilyPairing` stay unchanged.

### 4.4 Sending: `locationshare/family/FamilyPushChannel.kt` (channel `FAMILY_PUSH`, storage key "family", unchanged)

- `availabilityFor(number)`: Available if QR-paired (v1) **or**
  (`identity.isVerified && directory.cached(number)?.status == app_user`), else
  `NeedsSetup(NOT_PAIRED)`. Rename it in strings: `channel_family_push` → "Urgent Ring app
  (encrypted)", `channel_family_push_desc` → "End-to-end encrypted, straight to their Urgent
  Ring app.", `channel_family_push_needs_pairing` → "They need Urgent Ring with a verified
  number (or pair by QR code)."
- `send()`: a **QR pairing wins** if it exists (no server needed). Otherwise v2:
  `peerFor(number, maxAge = 24 h)`, then `FamilyRelayClient.sendLocation(...)` with
  `idempotencyKey = base64url(SHA-256(callKey + ":family"))[0..32]`. It keeps the 2 attempts
  with a 4 s gap and then `notifyAutoSent(viaFamilyPush = true)`.
- **WhatsApp fallback** (owner: "if not an app user → WhatsApp from my number"):
  - New pure `ChannelSelector.fallbackPlan(plan, accepted, skipped, gate, fallbackSetting, waAvailable)`.
    When `FAMILY_PUSH` was selected and either wasn't accepted or was skipped as `NOT_READY`,
    and `WHATSAPP_SERVER` isn't selected, and the setting is on, and
    `gate.isAllowed(WHATSAPP_SERVER)`, and the server channel is available, the result is a plan
    with only `[WHATSAPP_SERVER]` and the same consent, ring, notice and delay checks.
  - `LocationShareManager.onMissedCall` runs it after the first `dispatch`, using the same
    location fix. It is logged in the Activity log as `wa_server` with the detail
    `FALLBACK_NO_APP`.
  - Setting `familyWhatsAppFallback` (`family_whatsapp_fallback`, default true): "If they don't
    have Urgent Ring, send by WhatsApp instead (Basic)". It lives in the Location sharing screen.
  - The tier gate is untouched: the fallback doesn't run on Free, which leaves tap-to-send.
  - Selecting WhatsApp explicitly as well as the app channel keeps today's semantics: both send.
    That is the owner's "in addition, if enabled".
- Defaults when adding a family member (4.6): app user → `{family}`; not an app user →
  `{wa_server}` if the gate allows, else `{tap}`. Auto SMS stays as it is (debug / flag).

### 4.5 Receiving: `FamilyInboxHandler`, wired in `FamilyMessageHandler.handle`

`FamilyMessageHandler.handle(event)`: if `event.topic == identity.inboxTopic`, call
`FamilyInboxHandler.handle(event)` (and advance `lastInboxSeconds`). Otherwise it uses the
existing v1 pairing path, unchanged.

`FamilyInboxHandler`:
1. Parse the wrapper `{"v":2,"type":...}`. For `sys`, start
   `FamilyRequests.sync()` / `identity.refresh()` (the content is never trusted). For anything
   else, drop it.
2. `parseHeader`. `recipientKeyId` must equal my key id; if not, drop it (a stale key).
3. Sender key. Decrypting needs the sender's static public key, so the server copies it from
   `family_identities` into the ntfy wrapper as `"spk"`. The client can't choose it (backend
   FAMILY_V2.md sections 1.8 and 6.4).
   - Check `keyId(spk) == senderKeyId`, then open the envelope with `spk` and read `from`.
   - **Bind `from` to `spk`**: either the pin in `family_peers` for `from` has this keyId, or a
     free lookup (backend section 1.7) of `from` returns this keyId.
   - On a mismatch, drop the message and log "sender key doesn't match their number" (no
     numbers in the log).
   - A malicious server could pair a forged `spk` with a lookup answer that agrees with it.
     That is the TOFU residual risk disclosed in the threat model. Pins and the key-change
     notice (step 5) limit it to first contact.
4. Replay: `at > lastPeerSentAtMillis`, or `id` not in `recentIds` (the last 32, kept 24 h), and
   no older than 12 h, and `to == my verifiedNumber`. Then claim it atomically in the DAO.
5. Key pinning: if the first pin is set → store it. If the number is known with a **different**
   key and the directory confirms the new key → update the pin, set `keyChangedMillis`, and show
   "Security key changed for %s" on the Family screen (`family_key_changed`).
6. Trust policy for `kind=loc`. It is an **alert** (`FamilyAlertNotifier.showLocationV2`, the
   existing channel and map intent, title "%s missed your call" or "%s missed your WhatsApp
   call") when `from` is in my contacts, or in my Location sharing list, or I accepted a
   request with them, or there is a QR pairing, or `trust == allowed`. Otherwise it is a
   **quiet** notification on a new low-importance channel `family_unknown` ("%s shared their
   location with you") with actions **Show on map** / **Block**. `trust == blocked` → drop it,
   and the server block is already set.
7. `kind=addreq` / `addresp` → `FamilyRequests` (item 5).
8. `inboxAlertsEnabled == false` → keep the state, show nothing (like `receiveEnabled` in v1).

### 4.6 Listener: `locationshare/family/FamilyListener.kt`, `FamilyListenerService.kt`, `FamilyPollWorker.kt`

- `subscriptions(pairings, inbox: Pair<String, String>?)`: merge the inbox topic into its
  server's group.
- `wantsService(pairings, inboxAlertsOn)` = any pairing with receive on **or**
  (verified && inbox alerts on).
- `sync()` also wants the poll worker when verified. `FamilyListenerService.watch()` combines
  `pairings` and `identity` flows.
- `FamilyPollWorker` also calls `FamilyRequests.sync()` at most once an hour.

### 4.7 Backend client: `backend/BackendClient.kt`, `ApiModels.kt`

Add `familyMe`, `familyVerifyStart`, `familyVerifyConfirm`, `familyRotateKey`,
`familyRotateInbox`, `familyDelete`, `familyLookup`, `familyRelay`, `familyCreateRequest`,
`familyListRequests`, `familyRespondRequest`, `familyCancelRequest`, `familyBlock`,
`familyUnblock`, plus their models and `ApiJson` parsers. Error codes: `not_verified`,
`key_mismatch(which)`, `otp_invalid(attemptsLeft)`, `otp_expired`, `otp_locked`,
`delivery_blocked`, `delivery_unavailable`, `request_exists`, and `features.familyV2` in
`ServerFeatures` (missing means true).

### 4.8 UI: `ui/family/FamilyScreen.kt`, `FamilyViewModel.kt`, new `FamilyV2Sections.kt` and `VerifyNumberSheet.kt`

New layout, top to bottom:
1. **Your number** card.
   - Not verified: "Verify your number so family members who use Urgent Ring get your location
     in the app, encrypted." with a **Verify by WhatsApp** button.
   - The sheet: number field (pre-filled with the country code), then "We'll send a 6-digit
     code to your WhatsApp from Urgent Ring", then a code field with a resend countdown and
     attempts left.
   - Verified: "+44 •••• 321 verified", with **Change number** and **Remove** (removal
     confirmation explains what is deleted on the server).
   - `moved`: "Your number is now verified on another phone. Verify again to use it here."
2. **Family** list: Location sharing contacts that have an automatic channel, plus QR pairings.
   Each row has a status line: "Gets your location in their Urgent Ring app" / "Not on Urgent
   Ring: WhatsApp (Basic) or tap-to-send" / "Paired by QR code" / "Security key changed". The
   send switch is the existing per-contact channel switch.
3. **Requests**: incoming (Accept / Decline / Block) and outgoing (Pending, Cancel; Accepted).
4. Actions:
   - **Add family member** (contact picker, then lookup, then the result dialog with default
     channels as in 4.4, then `insertOrKeep` and `setChannels`).
   - **Ask to be added** (item 5).
   - **Pair with a QR code instead** (the existing v1 flow, moved to a secondary
     `OutlinedButton` and an overflow, unchanged).
5. Footer: "Receive family alerts" switch (`familyInboxAlertsEnabled`) and the listener status
   line (existing).

`ui/locationshare/LocationShareScreen.kt`: a channel row status for "Urgent Ring app"
(app user / not / unverified self → "Verify your number first" link to Family) and the
WhatsApp-fallback switch from 4.4. **No plan UI changes.** `billing/` and `ChannelGate` are
untouched, and in-app delivery stays `Tier.FREE` (Plans.kt already maps `FAMILY_PUSH` to FREE).

### 4.9 How QR stays optional and coexists

- The same channel (`FAMILY_PUSH`) and storage key. A QR pairing is preferred for sending
  because it uses no server at all.
- A QR-paired number is also trusted for the v2 inbox (trust policy, step 6), but v1 and v2
  messages use different topics and formats and never mix.
- Unpairing by QR doesn't touch the v2 state, and removing the v2 identity doesn't touch
  pairings.
- A user who never verifies keeps exactly today's behaviour.

### 4.10 Deleting data

`ui/help/HelpFeedbackScreen.kt` (or wherever "Delete server data" lives) calls
`DELETE /v1/devices/me`. That already covers the family rows on the server. Locally it wipes
`FamilyIdentity`, `family_peers` and `family_requests`, and calls `FamilyListener.sync`. "Remove
my number" on the Family screen calls only `DELETE /v1/family/me`.

### 4.11 Disclosures and privacy policy

- `PRIVACY_POLICY.md`, new section "Optional: verified number and in-app family alerts", which
  says:
  - your phone number is sent to the Urgent Ring server to send you a code by WhatsApp, and
    then stored only as a keyed hash plus a masked form (country code and last 3 digits);
  - the server stores your app's public key and a random inbox channel name;
  - other verified users who already know your number can find out that you use Urgent Ring
    and get your public key, and nothing else;
  - locations sent app to app are end-to-end encrypted, and the server and ntfy see only
    encrypted data, sender and recipient key ids, times and sizes;
  - add-request metadata (who asked whom, when, and the outcome) is kept up to 30 days, and the
    relay log 7 days;
  - automatic WhatsApp messages are **not** end-to-end encrypted, because the server writes and
    sends them;
  - where to delete it.
- Update the WhatsApp section: missed WhatsApp calls from family can send a location.
- `docs/` is not touched here. The live `docs/index.html` policy on `main` must be updated
  before release. The Play **Data safety** form must add "Phone number" (collected, account
  management / app functionality, not shared) and keep "Approximate/precise location" (shared
  E2E in-app; with the server for WhatsApp).
- `LocationDisclosureDialog` v3 (3.8) mentions the directory and in-app delivery.
  `VerifyNumberSheet` shows its own short disclosure before sending the number
  (`family_verify_disclosure`).

### Item 4 tests (JVM)

- `FamilyEnvelopeTest`: seal/open round-trip; RFC 7748 X25519 vectors through Tink;
  deterministic vectors with an injected ephemeral key and nonce (pinned hex); a wrong
  recipient key, a wrong sender key, a flipped header byte, a flipped ciphertext byte, a
  truncated envelope, a wrong version or suite, and an all-zero DH all return null; `keyId`
  vector.
- `FamilyPayloadTest`: encode/decode for every kind; padding to 256; rejects out-of-range
  lat/lng, oversized fields, an unknown `v`, and a missing `to`.
- `InboxPolicyTest` (pure parts of the handler): replay / id / age / `to` checks; trust → alert
  vs quiet vs drop; key-change decision.
- `ChannelSelectorFallbackTest`: the fallback only when the app channel failed or wasn't
  available, the gate allows WhatsApp, the setting is on, and WhatsApp isn't already selected;
  never on uncertain, short-ring, notice-off or outdated consent.
- `FamilyListenerTest`: subscriptions merge the inbox; `wantsService` with the inbox only.
- `ApiJsonFamilyTest`: parses every v2 response and error.
- Room migration test 6 → 7 (`MigrationTestHelper`, if androidTest exists; otherwise a schema
  JSON check).

---

## Item 5: asking to be added to someone's family list

### 5.1 `locationshare/family/v2/FamilyRequests.kt`

- `ask(number, name, message?)`: verified only. `peerFor(number)` (must be an app user) →
  payload `addreq` → `POST /v1/family/requests`. Saves the `out/pending` row. Errors:
  `request_exists` → "You already asked them"; not an app user → "They don't use Urgent Ring
  with a verified number yet" (`family_request_not_user`).
- `sync()`: `GET /v1/family/requests?dir=in` and `?dir=out`. For incoming envelopes, run the
  same open/verify as 4.5 and upsert the local rows (name and number come from the decrypted
  payload, then the contact name if the number is in contacts). Outgoing states update.
  Rows not on the server anymore become `expired`.
- `accept(request)`:
  1. If the location disclosure isn't accepted (current version), or background location is
     missing, **open the app** on the Family screen instead (the notification action uses a
     PendingIntent to `MainActivity` with the route).
  2. Pin the requester's key, `POST respond accept` with an `addresp` envelope.
  3. `FamilyPairingRepository.setSendEnabled(number, name, true)`: this adds the requester to
     the Location sharing list with `FAMILY_PUSH`, reusing the existing logic.
  4. Turn the master switch on only if the list was otherwise empty (same rule as
     `savePairing`).
  5. Offer "Ask Sam to share with you too?"
- `decline(request)` / `block(request)`: `POST respond`. `block` also sets
  `family_peers.trust = blocked` locally.
- `cancel(request)`: `DELETE`.
- An incoming `addresp`: mark the outgoing row `accepted` and notify "%s added you. You'll get
  their location when they miss your call." (`family_request_accepted`).

### 5.2 Notifications: `locationshare/family/FamilyAlertNotifier.kt`

- New channel `family_requests` (default importance).
- The notification "%1$s (%2$s) asks to get your location when you miss their call"
  (`family_request_title` / `_text`) has actions **Accept** / **Decline** / **Block**, handled
  by a new `FamilyRequestActionReceiver` (`exported=false`, registered in the manifest).
  Accept goes through the app when consent is missing (5.1 step 1).
- The `addreq` `msg` is shown as plain text, at most 80 characters, with no links (use
  `setContentText`, no autoLink).

### 5.3 Limits (client side, on top of the server's)

At most 1 pending outgoing request per number. The UI disables **Ask** while one is pending.
The server's 429 shows "Too many requests today. Try again tomorrow."
(`family_request_rate_limited`).

### Item 5 tests (JVM)

- `FamilyRequestStateTest` (a pure reducer): server list plus local rows → states; expired
  rows; a suppressed request seen as pending by the requester; an accepted `addresp` updates
  the outgoing row; duplicate envelopes are ignored.
- The accept path builds the right channel set (`FAMILY_PUSH` added, others kept) and runs the
  master-switch rule (reuse the `FamilyPairingRepository` tests, if they are JVM-testable
  through fake DAOs; otherwise the pure helper `acceptedChannels(current)`).

---

## Strings (new keys, all in `strings.xml`)

`perm_miui_autostart_title/_desc`, `perm_miui_popup_title/_desc`, `perm_unverified_confirm`,
`permission_state_unverified`, `whatsapp_listener_stopped`, `whatsapp_listener_fix`,
`alert_fullscreen_title/_desc`, `perm_overlay_title/_desc`, `g1_onb_overlay_title/_desc/_hint`,
`overlay_banner_text`, `location_prompt_title_whatsapp`, `activity_log_source_whatsapp`,
`location_share_whatsapp_calls_title/_desc/_needs_listener`, `whatsapp_disclosure_location_line`,
`family_verify_*` (title, desc, disclosure, number_hint, send_code, code_hint, resend_in,
attempts_left, verified_as, change, remove, remove_confirm, moved, errors for every code in
backend section 1.11), `family_add_member`, `family_add_result_app_user`,
`family_add_result_not_user`, `family_ask_to_be_added`, `family_pair_qr_instead`,
`family_status_app`, `family_status_not_user`, `family_status_qr`, `family_key_changed`,
`family_unknown_sender_title/_text`, `family_block`, `family_request_*` (title, text, accept,
decline, block, accepted, not_user, exists, rate_limited, pending, cancel), `family_inbox_alerts`,
`family_whatsapp_fallback_title/_desc`, `location_auto_sent_title_whatsapp_call`, plus the
updated `channel_family_push*` and disclosure texts.

## Settings added (`data/SettingsRepository.kt`)

`fullScreenAlertEnabled` (true), `miuiAutostartConfirmed` (false), `miuiPopupConfirmed`
(false), `locationShareWhatsAppCalls` (true), `familyWhatsAppFallback` (true). Identity state
lives in `FamilyIdentity`'s own prefs, not DataStore, because the private key must not live in
DataStore. `LOCATION_DISCLOSURE_VERSION` = 3.

## Manifest (`app/src/main/AndroidManifest.xml`)

`SYSTEM_ALERT_WINDOW`; receiver `FamilyRequestActionReceiver` (`exported=false`). No new
foreground-service type (the existing family listener service is reused).

## Owner decisions still open (the build uses the defaults in brackets)

1. WhatsApp fallback when the contact only has the in-app channel and isn't reachable
   [on, Basic only, setting in Location sharing].
2. A location from a verified sender who isn't in your contacts or family list [quiet
   notification with Block, not an alert].
3. Re-consent: the disclosure goes to v3, so existing testers must accept again before
   automatic sends resume [yes].
4. Adding Tink (`tink-android`) for X25519 [yes].
5. Production ntfy: self-hosted next to the backend with publish auth [recommended], or
   ntfy.sh.
6. Meta approval for the `urgentring_verify` authentication template is needed before Cloud
   OTP works. Until then the shared pool sends the code (ban risk, capped at 100 a day).
