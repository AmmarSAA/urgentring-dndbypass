# Privacy Policy for Urgent Ring

**Last updated: November 14, 2026**

Urgent Ring ("the app") is developed by Ammar S. ("we", "us"). This policy explains
what the app accesses on your device and how that information is handled.

The hosted version of this policy is `docs/index.html`; both say the same thing.

## What the app accesses

- **Phone call state and caller number** (`READ_PHONE_STATE`, and caller ID via
  Android's Call Screening role) — used to detect when the same number has called
  repeatedly, so it can ring through your Silent/Do Not Disturb settings, to notice
  when a call ends or is missed, and (only if you use location sharing) to tell whether
  a missed call came from one of the numbers you picked. Withheld, private or unknown
  numbers are ignored unless you turn on "Count hidden / withheld numbers".
- **Contacts** (`READ_CONTACTS`) — used to show a caller's saved name on the
  incoming-call screen and in notifications, to let you pick a contact when creating a
  caller rule, and to let you pick the contacts you may want to share your location
  with. Your contact list is read on the device and never uploaded.
- **Answering or ending a call** (`ANSWER_PHONE_CALLS`) — used only when you tap
  Answer or Decline on the app's own incoming-call screen.
- **Notifications and full-screen alerts** (`POST_NOTIFICATIONS`,
  `USE_FULL_SCREEN_INTENT`) — used to show the urgent incoming-call screen and the
  "tap to send your location" notification.

## Optional: sharing your location after a missed call

This feature is **off by default**. Before it can be turned on, the app shows a notice
explaining that it collects location data, **including when the app is closed or not
in use**, and asks you to accept. It only does anything for the specific contacts you
select in the app's "Location sharing" settings.

- **Location** (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, and optionally
  `ACCESS_BACKGROUND_LOCATION`) — when you miss a call from a contact you selected, the
  app reads your current location once. If you granted "Allow all the time", it does
  this right away, while the app is closed, so the message is ready when you look at
  your phone. If you did not, it reads your location when you tap the notification.
  Location is used only to let you share it with the contacts you picked, and for
  nothing else.
- **You always send it yourself.** The app never sends text messages and does not have
  permission to. It shows a notification saying "Missed call from X — tap to send your
  location". Tapping it opens your own SMS app (or WhatsApp, if you chose that) with a
  message and a map link already filled in. Nothing is sent unless you press Send there.
- Your location is not sent to us or to anyone else. It is held on your device only
  until you use or dismiss the notification, and is not kept in any history. You can turn the feature off or
  remove a contact at any time.

## Where that data goes

**Nowhere but your device, unless you choose to send a message.** Urgent Ring has no
server or backend. Call history (caller numbers and times), caller rules, the contacts
you selected for location sharing, and settings are stored only in a local database on
your phone. The app contains no analytics SDK and no advertising SDK, and never
transmits your calls, contacts, numbers or location to us or to any other service.

The only information that can leave your phone is a location message that you
yourself send to a contact through your SMS app or WhatsApp.

## Diagnostics log

The app keeps a short local diagnostics log (the "Debug logs" screen) to help solve
problems. Phone numbers in it are partly masked. It stays on your
device and is only shared if you copy it and send it to us yourself, for example in a
support email.

## Sharing

We do not sell, rent, or share any data with third parties, and we never receive your
data. A location message you choose to send goes directly from your phone to the
person you picked, through your mobile carrier or WhatsApp, which have their own
privacy policies.

## Deleting your data

Uninstalling the app removes all of its locally stored data. You can also clear it at
any time via Android Settings → Apps → Urgent Ring → Storage → Clear data.

## Third-party links

The app's Donate and Help & Feedback buttons open external services (Buy Me a Coffee,
Ko-fi, or your email app) outside the app. Those services have their own privacy
policies, which we don't control.

## Changes to this policy

We may update this policy as the app changes. Continuing to use the app after an
update means you accept the revised policy.

## Contact

Questions about this policy or the app: **contact@ammarsaa.com**
