# Permissions and sensitive APIs, release build v0.3.0

Every permission in the **release** merged manifest, with the justification Play asks for (in a
declaration form, or in review notes if a reviewer asks).

Sources: `app/src/main/AndroidManifest.xml` (app permissions and components),
`app/src/debug/AndroidManifest.xml` (debug-only additions), `app/build.gradle.kts`
(dependencies that merge in permissions).

## Check the real merged manifest after the release build

The merged manifest in `app/build/intermediates` is from Nov 15 (v0.2.0) and is stale. After the
release build, run:

```
bundletool dump manifest --bundle app/build/outputs/bundle/release/app-release.aab | grep uses-permission
```

Expected: the 16 app permissions in the table below, plus the library ones in the second table.
**Not expected:** `SEND_SMS`, `READ_SMS`, `RECEIVE_SMS`, `READ_CALL_LOG`, `WRITE_CALL_LOG`,
`PROCESS_OUTGOING_CALLS`, `AD_ID`, `QUERY_ALL_PACKAGES`, `ACCESS_WIFI_STATE`. If one shows up,
find the dependency that added it before uploading.

## Debug-only (not in the release build)

| Permission / setting | File | Why it is debug-only |
|---|---|---|
| `SEND_SMS` | `app/src/debug/AndroidManifest.xml` | Automatic location text. Restricted SMS permission; stays debug-only until Play approves an SMS Permissions Declaration (`AUTO_SMS_AVAILABLE=false` for release in `app/build.gradle.kts`). No SMS / Call Log declaration is needed for v0.3.0. |
| `usesCleartextTraffic="true"` | `app/src/debug/AndroidManifest.xml` | Lets debug builds reach a local backend over http. Release is https only. |

`READ_CALL_LOG` is **not** used by any build. Missed calls are detected from call state
(`READ_PHONE_STATE`) and the Call Screening role, not from the call log.

## App permissions (release)

| Permission | Type | Play form? | Justification |
|---|---|---|---|
| `USE_FULL_SCREEN_INTENT` | Special (Android 14+: granted only to calling/alarm apps) | **Yes**: Full-screen intent declaration | Shows the urgent incoming-call screen over the lock screen while a phone or WhatsApp call is ringing through Silent/DND. Used only for that live call. See `full-screen-intent-declaration.md`. |
| `SYSTEM_ALERT_WINDOW` | Special app access (user grants "Display over other apps") | No form | Android 10+ blocks starting an activity from the background unless the app holds this; Android 15+ also needs a visible overlay at that moment. Urgent Ring draws over other apps only while an urgent call is ringing (a small banner, or the call screen itself), so the call screen can open while the user is in another app. Requested from the Setup check only while "Full-screen urgent alert" is on. Reads nothing from other apps. |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | Dangerous (runtime) | Covered by the location declaration | Read the location once after a missed call from a contact the user picked, to share it with that contact. Off by default, behind a prominent disclosure. |
| `ACCESS_BACKGROUND_LOCATION` | Dangerous, restricted | **Yes**: Location permissions declaration + demo video | The missed call happens while the app is closed and the phone is usually locked; automatic sends need the location then. See `background-location-declaration.md`. |
| `READ_PHONE_STATE` | Dangerous (runtime), not in the SMS/Call Log group | No form | Detects when an incoming call ends or is missed, so the alert stops at once and a missed call from a selected contact can be recognised. Does not read the call log or device identifiers. |
| `ANSWER_PHONE_CALLS` | Dangerous (runtime), not in the SMS/Call Log group | No form | Used only when the user taps Answer or Decline on the app's own incoming-call screen, so it controls the real cellular call. |
| `READ_CONTACTS` | Dangerous (runtime) | No form | Shows the caller's saved name, lets the user pick contacts for caller rules and location sharing. Read on the device only, never uploaded. |
| `POST_NOTIFICATIONS` | Dangerous (runtime, Android 13+) | No form | Urgent-call notification, "tap to send your location", "location sent" notice (required for automatic sending), family alerts and add-requests, the ongoing listener notification. |
| `CAMERA` | Dangerous (runtime) | No form | Only to scan a family member's pairing QR code when the user taps "Scan their code". Processed on the device; nothing is saved. `android.hardware.camera` is `required="false"`. |
| `FOREGROUND_SERVICE` | Normal | - | Needed by `FamilyListenerService` (and WorkManager on Android 11 and lower). |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Normal, but **Play declaration required** | **Yes**: Foreground service permissions (App content) | `FamilyListenerService`, `foregroundServiceType="specialUse"`. Subtype (in the manifest `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`): "Receives end-to-end encrypted missed-call location alerts from a family member's Urgent Ring (paired by QR code, or with a verified number) over a long-lived connection to a self-hostable ntfy push relay (no Firebase). Runs only while the user has a pairing or a verified number with alerts switched on." No other FGS type fits: it is not data sync, location, media, phone call or messaging in Android's sense. The user sees an ongoing notification and can switch alerts off per pairing. Video for the form: show enabling alerts, the ongoing notification, and an alert arriving. |
| `RECEIVE_BOOT_COMPLETED` | Normal | - | `FamilyBootReceiver` restarts the family listener after a reboot or app update, only while a pairing or verified number has alerts on. |
| `INTERNET` | Normal | - | Urgent Ring API (`ur-api.z88.tech`: number verification, lookups, encrypted relay, automatic WhatsApp) and the ntfy relay. No analytics or ads. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Normal, **Play policy restricted** | No form; be ready to justify | The app must react within seconds to incoming calls (Call Screening service, WhatsApp-call listener) and keep the family relay connection open without Firebase. Aggressive OEM battery managers otherwise kill these. The user is sent to the system dialog from the Setup check and can refuse; the app still works, less reliably. |
| `MODIFY_AUDIO_SETTINGS` | Normal | - | Raises the alarm-stream volume so an urgent call is audible while the phone is on Silent/DND. |

## Permissions merged in by libraries (expected, verify with bundletool)

| Permission | From | Note |
|---|---|---|
| `com.android.vending.BILLING` | `com.android.billingclient:billing:9.1.0` | Google Play subscriptions (Basic/Pro; buttons hidden during testing). |
| `ACCESS_NETWORK_STATE` | WorkManager / Billing | Network constraints for the automatic-send worker; normal permission. |
| `WAKE_LOCK` | `androidx.work:work-runtime-ktx:2.9.1` | WorkManager internals; normal permission. |
| `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` | WorkManager | Already declared by the app. WorkManager's `SystemForegroundService` is used only on Android 11 and lower for the expedited `AutoLocationWorker` (`locationshare/AutoLocationWorker.kt`, `getForegroundInfo`). |
| `com.dndbypass.urgentring.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | `androidx.core` | Signature permission for non-exported dynamic receivers; nothing to declare. |

## Roles, bound services and special access (no `uses-permission`, but reviewers look)

| API | Component | Justification |
|---|---|---|
| Call Screening role (`ROLE_CALL_SCREENING`, `BIND_SCREENING_SERVICE`) | `screening/UrgentCallScreeningService.kt` | Gives the incoming caller number before it rings, so repeat calls can be counted and chosen callers ring through. The app never rejects, silences or logs calls off the device. |
| Notification listener (`BIND_NOTIFICATION_LISTENER_SERVICE`) | `screening/WhatsAppCallListener.kt` | Optional "Ring through for WhatsApp calls", off by default, behind an in-app disclosure, then Android's Notification access screen. Drops every notification not from WhatsApp / WhatsApp Business at once, checks WhatsApp's only for calls (by type, not text), reads caller name and call state; message text is never read; nothing is sent off the phone except a location share the user set up. Default filter types `conversations|alerting|ongoing` (minimisation). No Play form, but Play's User Data policy requires the prominent disclosure, which the app shows. |
| Quick Settings tile (`BIND_QUICK_SETTINGS_TILE`) | `tile/UrgentRingTileService.kt` | Turns Urgent Ring on/off. |
| Package visibility (`<queries>`) | `com.whatsapp`, `com.whatsapp.w4b`, `geo:` and `https` VIEW intents | Opens WhatsApp for calls and tap-to-send, opens a map app for received locations. No `QUERY_ALL_PACKAGES`. |
| Accessibility service | Not used | |
| Exact alarms (`SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM`) | Not used | |
