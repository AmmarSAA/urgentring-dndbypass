# Privacy Policy for Urgent Ring

**Last updated: November 24, 2026**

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
  "tap to send your location" notification and the "location sent" notice.
- **Notification access** (optional, off by default) — only used by "Ring through for
  WhatsApp calls"; see the next section.

## Optional: WhatsApp calls ringing through

This feature is **off by default**. When you turn on "Ring through for WhatsApp calls", the
app first explains what it needs, then sends you to Android's Notification access setting.

- **Notification access** (Android's notification listener) — Android passes every
  notification to apps with this access. Urgent Ring discards every notification that does
  not come from WhatsApp or WhatsApp Business without looking at it, and only checks whether
  a WhatsApp notification is a call (from its type, not its text). For calls it reads who is
  calling (the name or number WhatsApp shows) and whether the call is ringing, answered or
  ended. That is used only to apply your caller rules, so a
  repeat or chosen caller can ring through Silent/Do Not Disturb like a phone call.
- Message contents and every other notification are never read, stored or sent. The only
  thing kept is the same short call history used for phone calls (the caller's number,
  or their WhatsApp name when no number is known, and the time), deleted after 7 days.
- You can turn the feature off in the app, or remove Notification access in Android
  Settings, at any time.

## Optional: sharing your location after a missed call

This feature is **off by default**. Before it can be turned on, the app shows a notice
explaining that it collects location data, **including when the app is closed or not
in use**, that it can **send your location automatically**, and how; and asks you to
accept. It only does anything for the specific contacts you select in the app's
"Location sharing" settings, and only in the ways you choose for each contact.

- **Location** (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, and
  `ACCESS_BACKGROUND_LOCATION`) — when you miss a call from a contact you selected, the
  app reads your current location once. With "Allow all the time" it does this right
  away, while the app is closed or your phone is locked; this is required for the
  automatic options below. Without it, the app only offers tap-to-send and reads your
  location when you tap the notification. Location is used only to share it with the
  contacts you picked, and for nothing else.
- **Automatic text message** (`SEND_SMS`; only in app versions that offer it, only if you
  turn it on for a contact, and you confirm it separately for each contact) — right after a
  missed call from that contact,
  the app itself sends a normal text message from your phone and SIM to that contact's
  number: "<your name> missed your call. Location: <Google Maps link> (accuracy, time).
  Sent automatically by Urgent Ring." You are not asked each time. Text messages are not
  encrypted. It is sent at most once per missed call and at most once every 15 minutes per
  contact, and never for a waiting call that you may have answered. Your carrier's normal SMS charges apply. The permission
  is used for nothing else.
- **Limits on automatic sending** (automatic text message and family push) — the app
  sends automatically only after a call that rang for at least 15 seconds, so a quick ring
  cannot be used to fetch your location; at most once every 15 minutes per person; only
  while the "Location sent automatically" notification is allowed, because you get that
  notification every time your location is sent; and while anyone gets your location
  automatically, the app's main screen says so. In every other case you get the
  tap-to-send notification instead.
- **Family push** (only after you pair your phone with a family member's Urgent Ring by
  scanning a QR code in person; pairing is the consent step and can be undone at any
  time) — after
  a missed call from that family member, your location is sent automatically to their
  phone. It is encrypted on your phone with a key that only the two paired phones have,
  and delivered through the ntfy relay service (`ntfy.sh` by default, or a server you
  set). The relay only sees encrypted data and a random channel name, so it cannot read
  your location or who you are; like any web service it can see the IP address that
  connects to it, and when messages are sent. It keeps each encrypted message for up to
  about 12 hours (so a phone that was offline still receives it), then deletes it. The same works the other way: when your family member misses
  your call, their phone sends you their location, and you get a notification that opens
  it in your map app. To receive these, while you have a pairing with alerts on the app
  keeps a connection to the relay open in the background (shown by an ongoing
  notification, `FOREGROUND_SERVICE`) and checks it again after a restart
  (`RECEIVE_BOOT_COMPLETED`). The pairing (the name and number you entered for that
  person, the random channel name and the key) is stored only on the two phones; the key
  is only ever inside the QR code shown on one phone's screen (screenshots of it are
  blocked) and is never copied to the clipboard, a backup or a new phone. The
  camera (`CAMERA`) is used only to read the pairing QR code when you tap "Scan their
  code"; the image is processed on your phone and nothing is kept. You can switch
  sending or alerts off for each pairing, or unpair (which also tells the other phone).
  Family push, and for paid plans the Urgent Ring server, are the only reasons the app
  uses the internet (`INTERNET`).
- **Tap-to-send** (always available as the fallback) — a notification says "Missed call
  from X — tap to send your location". Tapping it opens your own SMS app (or WhatsApp,
  if you chose that) with a message and a map link already filled in. Nothing is sent
  unless you press Send there. It is also shown when an automatic send isn't possible
  or fails.
- **Automatic WhatsApp / Telegram** (Basic and Pro plans only, if you turn it on for a
  contact) — sent through the Urgent Ring server; see "Optional paid plans" below.
- Apart from automatic WhatsApp / Telegram, your location is never sent to us. It is not kept in any history: it is held on your
  device only until it is sent or the notification is used or dismissed. The Activity
  log lists each automatic send (contact, channel, time and whether it was sent or
  delivered) without the location, for 7 days. You can change the channels for a
  contact, remove a contact, turn the feature off or withdraw consent at any time.

## Optional paid plans (Basic and Pro)

Everything above is free. The Basic and Pro subscriptions add automatic WhatsApp and
Telegram messages, which are sent by the Urgent Ring server rather than by your phone.
Subscriptions are bought and managed only through Google Play; we never see your payment
details.

- **What is sent to the Urgent Ring server, and when:** when you buy or restore a plan, a
  random install id and the Google Play purchase token (to confirm the subscription with
  Google). After a missed call from a contact you set to WhatsApp or Telegram: your
  location (coordinates, accuracy and time), your time zone, the sender name you entered
  and, for WhatsApp, that contact's phone number. Nothing is sent for anyone else.
- **Who sends the message:** on Basic, Urgent Ring's shared WhatsApp numbers and its
  Telegram bot; on Pro, your own WhatsApp number if you choose to link it (an unofficial
  method that WhatsApp may restrict), otherwise Urgent Ring's official WhatsApp Business
  number or a shared number. The server writes the text itself; recipients can reply STOP
  and are then never messaged again.
- **Linking your own WhatsApp (Pro, optional):** the WhatsApp number you enter is sent to
  the server, which then holds the linked-device keys for your WhatsApp account (encrypted)
  until you unlink. Like WhatsApp Web, the server receives your incoming WhatsApp messages
  while it is linked. It ignores them and does not store them, except STOP / START replies
  from people it messaged for you, and it does not download your chat history.
- **What the server keeps:** it does not store your location. It keeps your install id and
  its access token; your subscription status (product, plan, expiry, renewal state) and a
  hash of the Google Play purchase token; the Telegram chats you connected (the chat id and
  whether it is a private chat or a group); your WhatsApp number and linked session if you
  linked one (see above); the sender name as a keyed hash; and a send log for the last 30
  days (channel, route, time, result, and the recipient's number only as a keyed hash), for
  abuse limits.
- **Who else receives it:** Google Play, to confirm and acknowledge your subscription; and,
  only to deliver the message you set up, WhatsApp / Meta (Urgent Ring's shared numbers, its
  official WhatsApp Business number through Meta's Cloud API, or your own linked WhatsApp)
  or Telegram (the Urgent Ring bot). They receive the message text with your sender name
  and location link and, for WhatsApp, the recipient's number. Each has its own privacy policy.
- You can unlink WhatsApp or Telegram in the app at any time, and delete everything the
  server holds for you (see "Deleting your data"). Cancelling the subscription is done in
  Google Play.

## Where that data goes

Urgent Ring has no account and no analytics or advertising SDK, and never transmits
your calls, contacts or numbers to us or to any other service, except what the optional
paid plans need (above: the chosen contact's number for WhatsApp, and your own number if
you link your WhatsApp). Call history (caller
numbers, or WhatsApp names, and times), caller rules, the contacts you selected for
location sharing, family push pairings, the automatic-send log and settings are stored
only in a local database on your phone.

The only information that can leave your phone is your location, sent to the contacts
you chose, in the ways you chose above: a text message through your mobile carrier, an
encrypted family push through the ntfy relay, a message you send yourself through
your SMS app or WhatsApp, or (paid plans) a WhatsApp / Telegram message sent by the
Urgent Ring server.

## Diagnostics log

The app keeps a short local diagnostics log (the "Debug logs" screen) to help solve
problems. Phone numbers in it are partly masked. It stays on your
device and is only shared if you copy it and send it to us yourself, for example in a
support email.

## Sharing

We do not sell or rent any data. Apart from the optional paid plans described above we
never receive your data; for paid plans, the server passes only what is needed to deliver
the message you set up to WhatsApp / Meta or Telegram, and the purchase token to Google
Play, as listed under "Who else receives it". A location message goes from your phone to the person you picked: by text message
through your mobile carrier, through WhatsApp if you send it there yourself, or as an
encrypted family push through the ntfy relay (which cannot read it). Carriers, WhatsApp
and the ntfy service have their own privacy policies.

## Deleting your data

Uninstalling the app removes all of its locally stored data. You can also clear it at
any time via Android Settings → Apps → Urgent Ring → Storage → Clear data. The app's data
is not included in backups or copied to a new phone.

**Paid plans: uninstalling does not delete your data on the Urgent Ring server.** Before
uninstalling, open **Plans → Delete my server data** in the app. This deletes the install
id, plan link, Telegram chat links, your linked WhatsApp session (the server logs out of
it) and the send log, and stops all automatic WhatsApp and Telegram messages. It does not
cancel your Google Play subscription; do that in Google Play. If you linked your own
WhatsApp, also check WhatsApp → Linked devices on your phone and remove Urgent Ring there
if it is still listed. If you already uninstalled, email **contact@ammarsaa.com** from the
Google account's email address with your Google Play order number (it starts with "GPA.")
and we will delete the server data for that subscription. Without a deletion, send-log
entries expire after 30 days and a linked WhatsApp session is closed and wiped 30 days
after the Pro plan lapses, but the install id, plan record and Telegram chat links stay
until deleted. After a deletion, abuse counters tied to the Google Play subscription (no
install id; recipients' numbers and the sender name only as keyed hashes) can remain for up
to 30 days, so that deleting and reinstalling can't reset the sending limits.

Uninstalling (or clearing data) does not tell a paired family member's phone: it keeps the
pairing, including the name and number it holds for you, until they unpair. To remove a
pairing from the other phone too, tap **Unpair** on the Family push screen before
uninstalling.

## Third-party links

The app's Support and Help & Feedback buttons open other apps or services (Google Play,
the share sheet, or your email app) outside the app. Those services have their own privacy
policies, which we don't control.

## Changes to this policy

We may update this policy as the app changes. If a change affects how your location is
used (for example a new way of sending it), the app shows the new location notice and asks
for your consent again before using your location that way; until you accept, it keeps
working only as you agreed before. Other changes take effect when published here.

## Trademarks

WhatsApp is a trademark of WhatsApp LLC. Urgent Ring is not affiliated with, endorsed by
or sponsored by WhatsApp or Meta.

## Contact

Questions about this policy or the app: **contact@ammarsaa.com**
