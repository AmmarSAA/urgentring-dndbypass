# Full-screen intent declaration (`USE_FULL_SCREEN_INTENT`), v0.3.0

Play Console: **App content → Full-screen intent permission**.

On Android 14+ (targetSdk 36 here), Play pre-grants `USE_FULL_SCREEN_INTENT` only to apps
whose core functionality is **calling** or **alarms**. Urgent Ring's core function is an
incoming-call alert, so declare it under **calling**.

## Answers

- **Does your app use the full-screen intent permission?** Yes.
- **Core functionality:** **Calling** (receiving incoming calls: the app shows an
  incoming-call screen with Answer / Decline for a live incoming call).

## Justification (paste, edit to taste)

> Urgent Ring is an incoming-call app for people who keep their phone on Silent or Do Not
> Disturb. When an incoming phone call or WhatsApp call is urgent (a caller the user marked
> as urgent, or the same caller ringing repeatedly within the user's chosen time window),
> Urgent Ring rings through Silent/DND and shows its own full-screen incoming-call screen,
> including over the lock screen, so the user notices the call while it is still ringing.
> For phone calls the screen's Answer and Decline buttons act on the real cellular call
> (ANSWER_PHONE_CALLS); for WhatsApp calls the screen opens WhatsApp to take the call.
> The full-screen intent is used only while that live incoming call is ringing and is
> dismissed as soon as the call is answered, declined or ends. It is never used for
> marketing, reminders, location messages or any other notification. Without it, the
> urgent call would only appear as a heads-up notification that is easy to miss on a
> locked phone, which defeats the purpose of the app.

## Where it is in the code (for your reference, not for the form)

- `app/src/main/AndroidManifest.xml` declares `USE_FULL_SCREEN_INTENT` and
  `IncomingUrgentCallActivity` (the call screen).
- `app/src/main/java/com/dndbypass/urgentring/screening/FullScreenCallNotifier.kt` calls
  `setFullScreenIntent(...)` only for the urgent incoming-call notification, after checking
  `NotificationManager.canUseFullScreenIntent()`
  (`permissions/PermissionsHelper.kt`).
- Triggers: `screening/UrgentCallScreeningService.kt` (phone calls, Call Screening role) and
  `screening/WhatsAppCallListener.kt` (WhatsApp calls, optional notification listener).
- The missed-call location notifications (`locationshare/`) never use a full-screen intent.

## If Play does not accept the calling use

The permission is then not granted on Android 14+. The app already handles that: the Setup
check / Permissions screen shows it as missing and links to the system setting, the alert
sound still plays, and the call shows as a heads-up notification (or over other apps via
`SYSTEM_ALERT_WINDOW` when the user allowed "Display over other apps").
