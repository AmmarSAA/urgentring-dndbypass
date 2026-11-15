# Play Console checklist: release 0.2.0 (versionCode 4)

Work through this in order. The declarations under **App content** must be done
before the release is sent for review, or Play blocks the rollout.

## 0. Before you build

- [ ] `app/build.gradle.kts` has `versionCode = 4`, `versionName = "0.2.0"` (codes 2 and 3 are
      already used on Play).
- [ ] `keystore.properties` is present with all four keys. `./gradlew bundleRelease`
      now fails with a clear error if it is not.
- [ ] Build: `./gradlew bundleRelease`, output in
      `app/build/outputs/bundle/release/app-release.aab`.
- [ ] Check the merged manifest of the AAB lists the permissions you expect, and that
      `SEND_SMS` is **gone**:
      `bundletool dump manifest --bundle app/build/outputs/bundle/release/app-release.aab | grep uses-permission`
      Expected: `READ_CONTACTS`, `POST_NOTIFICATIONS`,
      `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `MODIFY_AUDIO_SETTINGS`,
      `USE_FULL_SCREEN_INTENT`, `ANSWER_PHONE_CALLS`, `READ_PHONE_STATE`,
      `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`
      (the app has no WorkManager or other library that merges in extra permissions such
      as `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED` or `FOREGROUND_SERVICE`; if one shows up,
      find the dependency that added it before uploading). No
      `SEND_SMS`, `READ_SMS`, `READ_CALL_LOG` or other SMS/Call Log group permission.
- [ ] If `app/schemas/` was generated, commit it.
- [ ] Privacy policy page (`docs/index.html`) is deployed and shows "Last updated:
      November 14, 2026". The Play listing's privacy policy URL points at it.

## 1. SMS and Call Log permissions: remove

The app no longer sends SMS. Location sharing is tap-to-send: the app opens the user's
own SMS app (`ACTION_SENDTO smsto:`) or WhatsApp with the message filled in, and the
user presses Send.

- [ ] **App content → Sensitive permissions → SMS and Call Log permissions.** If a
      declaration was started for the previous build (`SEND_SMS`), withdraw or delete it,
      or answer that the app does not use these permissions. Once the uploaded AAB no
      longer requests `SEND_SMS`, the form should stop being required.
- [ ] Make sure no active track (internal, closed or open testing) still holds a build
      that requests `SEND_SMS`. Play checks every active track, so a stale testing build
      keeps the declaration requirement alive. Release 0.2.0 to those tracks too, or
      pause them.

## 2. Location permissions declaration (`ACCESS_BACKGROUND_LOCATION`)

**App content → Sensitive permissions → Location permissions.**

### Feature description (draft, edit to taste)

> Urgent Ring helps people who keep their phone on Silent or Do Not Disturb avoid
> missing urgent calls. An optional feature, off by default, lets the user pick
> specific trusted contacts (for example a partner or parent). When the user misses a
> call from one of those contacts, Urgent Ring reads the device's location once, right
> when the call is missed, and posts a notification: "Missed call from X — tap to send
> your location". Tapping it opens the user's own SMS app or WhatsApp with a map link
> pre-filled, and the user decides whether to press Send.
>
> Missed calls happen while the app is closed, so background location is what lets the
> location be ready the moment the user sees the notification, often when they are
> busy or driving. The location is read once per missed call from a selected contact,
> only while the feature is on. It is never sent to us or any server. It leaves the
> device only if the user sends the message themselves. Without background access the
> feature still works: the location is fetched when the user taps the notification.

### Is background location needed for core functionality?

Answer honestly: this is the **missed-call location sharing feature**, an optional
feature of the app, not the app's core function (ring-through for urgent calls).
Describe it as above. Point out that it is user-enabled, limited to user-selected
contacts, triggered only by a missed call, and always ends in a user-initiated send.

Fallback if Play rejects the background request: remove `ACCESS_BACKGROUND_LOCATION`
from the manifest and ship. The feature keeps working, because the location is fetched
when the user taps the notification. No other code change is needed.

### In-app prominent disclosure (what reviewers look for)

- It is a modal dialog, shown before any location permission prompt and before the
  location-share master switch is first enabled.
- The text says the app collects location data "even when the app is closed or not in
  use", what it is used for (sharing it with the contacts you pick after a missed call),
  and that it is not sent to the developer.
- It has explicit **Continue** / **No thanks** buttons. The switch stays off on
  **No thanks**.
- Foreground location (`FINE`/`COARSE`) is requested first. Background ("Allow all the
  time") is a separate, later step.

### Demo video shot list (unlisted YouTube link, aim for 30 to 60 seconds, screen recording on a real device or emulator)

1. Fresh install, open the app, go to **Location sharing**. The master switch is off.
2. Tap the master switch. The **prominent disclosure dialog** appears. Pause on it for
   about 3 seconds so the "even when the app is closed or not in use" sentence is
   readable.
3. (Optional, about 3 s) Tap **No thanks** and show the switch stays off. Tap the switch
   again.
4. Tap **Continue**. The system foreground location prompt appears. Choose "While using
   the app".
5. Show the separate step for background location: the app explains it, then opens the
   system screen, and the user picks **Allow all the time**.
6. Pick a trusted contact and choose the SMS channel.
7. Close the app (swipe from Recents). From a second phone or
   `adb emu gsm call <number>`, call and let it ring out (missed call).
8. The notification "Missed call from X — tap to send your location" appears.
9. Tap it. The SMS composer opens with the message and map link pre-filled, addressed
   to the caller.
10. The user presses **Send** in the SMS app. Optionally, also show discarding the
    message to make clear that nothing is sent automatically.

## 3. Full-screen intent declaration (`USE_FULL_SCREEN_INTENT`)

On Android 14+ (targetSdk 34+), Play only pre-grants `USE_FULL_SCREEN_INTENT` to apps
whose **core functionality is calling or alarms**. Other apps lose it by default.

- [ ] **App content → Full-screen intent permission.** Declare that the app uses it for
      **calling**. Justification draft:

  > Urgent Ring shows an incoming-call screen over the lock screen when a caller the
  > user marked as urgent (or a caller who rings repeatedly within the user's
  > threshold) calls while the phone is on Silent or Do Not Disturb. The screen has
  > Answer and Decline buttons that act on the real incoming cellular call
  > (`ANSWER_PHONE_CALLS`). The full-screen intent is used only for that live incoming
  > call, never for marketing or other notifications.

- [ ] If Play does not accept the calling use, the permission is not granted on
      Android 14+. The app already checks `NotificationManager.canUseFullScreenIntent()`
      and sends the user to the system setting from the Permissions screen. The alert
      still plays, and the call screen shows as a heads-up notification instead of over
      the lock screen. The location-share notification never uses a full-screen intent.

## 4. Other permissions (no Play form, but have the justification ready for review notes)

`READ_PHONE_STATE` and `ANSWER_PHONE_CALLS` are runtime permissions, but they are not in
the restricted SMS/Call Log group, so no declaration form is needed. If a reviewer asks:

- **`READ_PHONE_STATE`**: "Detects when an incoming call ends or is missed so the
  urgent-call alert stops immediately and missed calls from the user's selected
  contacts can be recognised. The app does not read the call log or device
  identifiers."
- **`ANSWER_PHONE_CALLS`**: "Used only when the user taps Answer or Decline on the
  app's own full-screen incoming-call screen, so that screen controls the real
  cellular call."
- **`READ_CONTACTS`**: "Shows the caller's name, lets the user pick contacts for caller
  rules and for location sharing. Read on-device only."
- **Call Screening role** (`ROLE_CALL_SCREENING`): provides the incoming caller number
  before it rings, so repeat calls can be counted. The app never rejects or silences
  calls.

## 5. Data safety form

General answers:

- Does the app collect or share any of the required user data types? **Yes** (because
  of location, see below).
- Is all of the user data collected by your app encrypted in transit? The app itself
  transmits nothing. The only transfer is a message the user sends through their SMS
  app or WhatsApp. If you declare location as collected (recommended below), answer
  **No**, because SMS is not encrypted in transit. This is the honest answer for the SMS
  channel.
- Do you provide a way for users to request that their data is deleted? **Yes**: all
  data is on-device. Users can turn the feature off, remove contacts, or clear app
  data or uninstall. Location is not kept in any history.
- No account system, so no account-deletion URL is needed.
- **Advertising ID** (App content → Advertising ID): **No**, the app does not use it.

Per data type:

| Data type | Collected? | Shared? | Notes |
|---|---|---|---|
| Location → Precise location | **Yes** (recommended) | **No** | Optional (user can turn it off), purpose **App functionality**, not processed ephemerally. |
| Location → Approximate location | **Yes** (recommended) | **No** | Same as precise. |
| Contacts | No | No | Read on-device only, never transmitted. |
| Phone numbers / call events ("Calls and messages") | No | No | Caller numbers, times and rules are stored only in the on-device Room database. |
| Messages (SMS) | No | No | The app does not send, read or store SMS. |
| App activity / analytics / crash logs | No | No | No analytics or crash SDK. The debug log is on-device, numbers masked, and leaves the device only if the user emails it. |
| Device or other IDs | No | No | |

Why location is "collected" but not "shared":

- Play defines *collection* as data leaving the device. The app never uploads location.
  It does, however, put location into a message that leaves the device through another
  app, and the in-app disclosure says the app "collects location data". Declaring it as
  collected keeps the Data safety form, the disclosure and the privacy policy
  consistent, and is the safer reading for a background-location app.
- *Sharing* with a third party is exempt when it is a **user-initiated action** where
  the user reasonably expects it (the user picks the recipient and presses Send in
  their own SMS/WhatsApp app). So **Shared: No**. Nothing is ever sent to the
  developer.
- If you want the stricter reading instead (location "not collected", since the app
  itself never transmits it), you can choose that. Keep the explanation above ready in
  case a reviewer asks.

## 6. Target API level

- [ ] targetSdk and compileSdk are **36**, which meets Play's current requirement for
      app updates. Nothing to do beyond confirming that the Console shows API 36 for
      the uploaded bundle.

## 7. Store listing and policy

- [ ] Remove any wording in the listing that says the app sends your location
      "automatically" or "texts your location". Use "tap to send" wording.
- [ ] Privacy policy URL points at the updated `docs/index.html`.

## 8. Release notes for 0.2.0 (en-US, under 500 characters)

```
New: share your location after a missed call (optional, off by default). Pick trusted contacts; when you miss their call, you get a notification. Tap it to open your SMS app or WhatsApp with your location ready, then you press Send. The app never sends messages itself.
Fixed: your own outgoing calls no longer count toward the repeat-call alarm.
Better international number matching.
Hidden/withheld numbers are ignored unless you turn on "Count hidden / withheld numbers".
Reliability and privacy fixes.
```

## 9. After rollout

- [ ] Watch **Policy status** and **Inbox** for the location and full-screen intent
      review outcomes before widening the rollout.
- [ ] If background location is rejected, follow the fallback in section 2. Remove the
      permission, bump to versionCode 4, and resubmit.
