# Location permissions declaration (`ACCESS_BACKGROUND_LOCATION`), v0.3.0

Play Console: **App content → Sensitive permissions → Location permissions**.

This replaces section 2 of `docs/PLAY_CONSOLE_CHECKLIST.md` (written for v0.2.0, when the
feature was tap-to-send only). In v0.3.0 the location can be **sent automatically**, so the
declaration, the in-app disclosure and the demo video must all say so.

## What changed since v0.2.0

| | v0.2.0 (live Alpha, versionCode 4) | v0.3.0 (versionCode 5) |
|---|---|---|
| Trigger | Missed phone call from a picked contact | Missed **phone call** or missed **WhatsApp call** from a contact the user picked |
| Delivery | Tap-to-send only | **In-app, end-to-end encrypted** to a verified family member's Urgent Ring app; **automatic WhatsApp** sent by Urgent Ring's server; **SMS** (automatic SMS is debug-only for now; tap-to-send SMS in release); **tap-to-send** (always the fallback) |
| Background location | Optional (got the message ready) | Required for every automatic option; tap-to-send still works without it |

## Feature description (paste, edit to taste)

> Urgent Ring helps people who keep their phone on Silent or Do Not Disturb avoid missing
> urgent calls. An optional feature, off by default, lets the user share their location with
> specific people they pick (for example a partner, parent or child) when they **miss a call
> from that person**, so the caller knows the user is safe and where they are even though
> they couldn't answer.
>
> The trigger is a missed phone call, or (only if the user also turned on "Ring through for
> WhatsApp calls") a missed WhatsApp call, from a contact on the user's Location sharing list.
> Missed calls happen while the app is closed and usually while the phone is locked in a
> pocket or bag, so the app needs background location to read the device's location once,
> right after the missed call. It reads it only once per missed call, only for the contacts
> the user picked, only after a call that rang for at least 15 seconds, and at most once every
> 15 minutes per person.
>
> For each contact the user chooses how the location is delivered: (1) end-to-end encrypted
> to that person's Urgent Ring app (both verified their phone numbers, or paired in person by
> QR code); (2) an automatic WhatsApp message sent by Urgent Ring's server; or (3) a
> "tap to send" notification that opens the user's SMS app or WhatsApp with the location
> filled in, where the user presses Send. Every automatic send shows a "Location sent"
> notification, and the main screen says while anyone receives the location automatically.
> If that notification is turned off, nothing is sent automatically.
>
> Before any location permission is requested, the app shows a prominent disclosure that it
> collects location data even when the app is closed or not in use, that it can send it
> automatically, and how; the feature stays off unless the user accepts. Location is used
> only for this feature, never for ads or analytics, and is not stored in any history.

## Is background location needed for core functionality?

Answer honestly: it is needed for the **missed-call location sharing feature**, which is an
optional feature, not the app's core function (ring-through for urgent calls). Point out
that it is user-enabled, limited to user-selected contacts, triggered only by a missed call
from that contact, and that every automatic send is notified.

Fallback if Play rejects the background request: remove `ACCESS_BACKGROUND_LOCATION` from
`app/src/main/AndroidManifest.xml`. The automatic options then stop working (the app falls
back to tap-to-send, which reads the location when the user taps the notification).

## In-app prominent disclosure (what reviewers look for)

Source: `app/src/main/res/values/strings.xml`, `location_disclosure_*` strings.

- Modal dialog, shown before any location permission prompt and before the Location
  sharing switch is first enabled. Explicit **Continue** / **No thanks**; the switch stays
  off on No thanks.
- Says the app "collects location data to share your location with the contacts you pick,
  after you miss a call from them, even when the app is closed or not in use"
  (`location_disclosure_collect`).
- Lists each automatic channel and what leaves the phone: missed WhatsApp calls
  (`location_disclosure_whatsapp_calls`), Urgent Ring app / end-to-end encrypted
  (`location_disclosure_family`), automatic WhatsApp through Urgent Ring's server with the
  location, sender name, time zone and recipient number (`location_disclosure_server`),
  limits (`location_disclosure_auto_limits`), tap-to-send (`location_disclosure_tap`).
- Foreground location is requested first; "Allow all the time" is a separate later step.

Note for the launch: during closed testing every device gets Basic features for free, so
automatic WhatsApp is available to all testers. The disclosure string still says "Basic and
Pro plans"; that is accurate while the promo maps everyone to Basic.

## New demo video (30 to 45 seconds, unlisted YouTube link)

Record on a real phone (screen recording) with a second phone to make the call. Keep the
release build installed. Show text long enough to read (about 3 s per dialog).

| # | Time | Shot |
|---|---|---|
| 1 | 0-3 s | Open Urgent Ring, go to **Location sharing**. The switch is off. |
| 2 | 3-9 s | Tap the switch. The **prominent disclosure** appears. Hold on the "even when the app is closed or not in use" sentence, scroll to the automatic WhatsApp and Urgent Ring app bullets. |
| 3 | 9-11 s | Tap **Continue**. System prompt: choose **While using the app**. |
| 4 | 11-15 s | The app explains background access, opens the system screen; pick **Allow all the time**. |
| 5 | 15-20 s | Add a contact (the second phone's number) and choose its delivery: **Urgent Ring app** (verified family) with "send by WhatsApp instead" on, or **WhatsApp (automatic)**. Show the per-contact confirm dialog. |
| 6 | 20-22 s | Lock the phone (press power). |
| 7 | 22-30 s | From the second phone, call and let it ring **at least 15 seconds**, then hang up (missed call). Optional variant: a missed **WhatsApp** call. |
| 8 | 30-35 s | The locked phone shows the **"Location sent automatically"** notification. |
| 9 | 35-40 s | Cut to the second phone: the Urgent Ring alert (end-to-end encrypted) or the WhatsApp message with the map link arrives. |
| 10 | 40-45 s | Back on the first phone: main screen banner says someone gets the location automatically; show the switch can be turned off. |

If time allows, add 3 s showing **tap-to-send**: a contact set to tap-to-send produces the
"Missed call from X - tap to send your location" notification and the SMS composer.
