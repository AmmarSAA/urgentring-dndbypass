# Privacy Policy for Urgent Ring

**Last updated: November 29, 2026**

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
- **Display over other apps** (`SYSTEM_ALERT_WINDOW`, only if you allow it) — lets the
  urgent incoming-call screen open while you are using another app ("Full-screen urgent
  alert", on by default; turn it off in the Setup check to get a notification instead). The
  app draws over other apps only while an urgent call is ringing. It reads nothing from
  other apps' screens.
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
  ended. That is used to apply your caller rules, so a
  repeat or chosen caller can ring through Silent/Do Not Disturb like a phone call, and (only
  if you also use location sharing, below) to notice a missed WhatsApp call.
- **Missed WhatsApp calls and location sharing** (only while location sharing is on and its
  "Also after missed WhatsApp calls" switch is on, which it is by default) — a WhatsApp call
  that rang and stopped without being answered, from a contact on your Location sharing list
  whom you set to share automatically, counts the same as a missed phone call: your location
  is sent to that contact in the ways you chose for them, as described below. To tell a
  missed call from an answered one, the app keeps, in memory only and only while the call
  rings, when it started ringing and who is calling. A call counts as missed only when WhatsApp
  also shows its own missed-call notification for that caller (the app checks the notification's
  type, not its text); otherwise, for example when the call was answered on WhatsApp on a
  computer or another device, you only get the tap-to-send notification. Declining the call in
  WhatsApp counts as missing it; answering or declining it on Urgent Ring's own call screen does
  not. Callers who are not on your Location sharing list never cause anything to be sent.
- Message contents and every other notification are never read, stored or sent. Apart from a
  location share you set up, nothing about your WhatsApp calls leaves your phone. The only
  thing kept is the same short call history used for phone calls (the caller's number,
  or their WhatsApp name when no number is known, and the time), deleted after 7 days.
- You can turn the feature off in the app, or remove Notification access in Android
  Settings, at any time.

## Optional: sharing your location after a missed call

This feature is **off by default**. Before it can be turned on, the app shows a notice
explaining that it collects location data, **including when the app is closed or not
in use**, that it can **send your location automatically**, and how; and asks you to
accept. It only does anything for the specific contacts you select in the app's
"Location sharing" settings, and only in the ways you choose for each contact. A "missed
call" means a missed phone call or, while "Ring through for WhatsApp calls" and "Also after
missed WhatsApp calls" are on, a missed WhatsApp call from a contact you set to share
automatically (see the section above); everything below applies to both in the same way,
except that a missed WhatsApp call from a contact set only to tap-to-send does nothing.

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
- **Limits on automatic sending** (automatic text message, the Urgent Ring app channel and
  automatic WhatsApp / Telegram) — the app
  sends automatically only after a call that rang for at least 15 seconds, so a quick ring
  cannot be used to fetch your location; at most once every 15 minutes per person; only
  while the "Location sent automatically" notification is allowed, because you get that
  notification every time your location is sent; and while anyone gets your location
  automatically, the app's main screen says so. In every other case you get the
  tap-to-send notification instead.
- **Urgent Ring app, with verified numbers** (only if you verified your own number, the
  family member verified theirs, and you chose "Urgent Ring app" for them; see "Optional:
  verified number and in-app family alerts" below) — after a missed call from that family
  member, your location is sent automatically to their Urgent Ring app, end-to-end
  encrypted: it is sealed on your phone with their app's public key, and the Urgent Ring
  server and the ntfy relay pass on only the encrypted data, which they cannot read.
- **Family push by QR code** (only after you pair your phone with a family member's Urgent
  Ring by scanning a QR code in person; pairing is the consent step and can be undone at any
  time; it needs no verified number and no Urgent Ring server) — after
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
  Family alerts (by QR code or verified number), automatic WhatsApp / Telegram through the
  Urgent Ring server, and the two checks below are the only reasons the app uses the
  internet (`INTERNET`). The app also asks the Urgent Ring server, without sending any
  identifier, which features are switched on and whether a free promotion is running (at
  most every few hours), and asks Google Play whether you have a subscription.
- **If they don't use Urgent Ring** — for a family member set to "Urgent Ring app" whom the
  Urgent Ring server reports as not a verified Urgent Ring user (and who never was one on your
  phone, and isn't paired by QR code), the app can send the automatic WhatsApp message
  instead, while "If they don't have Urgent Ring, send by WhatsApp instead" is on (it is by
  default) and your plan includes automatic WhatsApp. That message is sent by the Urgent Ring
  server, as described under "Optional paid plans", and is **not** end-to-end encrypted. Someone
  who uses Urgent Ring never gets their location by WhatsApp this way: if their app can't be
  reached (for example a network or server problem) or their security key changed and you
  haven't confirmed it, you get the tap-to-send notification instead. A number that blocked you
  before your phone ever found it on Urgent Ring looks the same as a number that isn't on Urgent
  Ring. Without Basic you get the tap-to-send notification instead.
- **Tap-to-send** (always available as the fallback) — a notification says "Missed call
  from X — tap to send your location". Tapping it opens your own SMS app (or WhatsApp,
  if you chose that) with a message and a map link already filled in. Nothing is sent
  unless you press Send there. It is also shown when an automatic send isn't possible
  or fails.
- **Automatic WhatsApp / Telegram** (Basic and Pro plans only, and Basic is free for
  everyone while the app is being tested; only if you turn it on for a contact) — sent
  through the Urgent Ring server; see "Optional paid plans" below.
- Apart from automatic WhatsApp / Telegram, your location is never sent to us in a form we
  can read (app-to-app alerts pass through our server only end-to-end encrypted). It is not kept in any history: it is held on your
  device only until it is sent or the notification is used or dismissed. The Activity
  log lists each automatic send (contact, channel, time and whether it was sent or
  delivered) without the location, for 7 days. You can change the channels for a
  contact, remove a contact, turn the feature off or withdraw consent at any time.

## Optional: verified number and in-app family alerts

This is **off until you verify your number** on the Family screen. It is free. Without it,
the app works as before, and pairing in person by QR code (above) needs no number at all.

- **Verifying your number:** you enter your own phone number and tap Send code. The number
  is sent to the Urgent Ring server, which sends a 6-digit code to it by WhatsApp from
  Urgent Ring's own WhatsApp number (Urgent Ring's official WhatsApp Business number through
  Meta's Cloud API, or one of its shared WhatsApp numbers). The code works for 10 minutes and
  5 tries. A number that replied STOP to Urgent Ring gets no code. After verification the
  server keeps your number only as a keyed hash plus a masked form (country code and last 3
  digits), never in plain text. It also stores your app's **public key** (the private key
  never leaves your phone; it is protected by Android's Keystore and is not in backups) and a
  random **inbox channel name** on the ntfy relay where your app receives messages.
- **Who can find you:** another verified Urgent Ring user whose app looks up a number they
  already have (only the numbers they choose: people in their Location sharing list, someone
  they add, or the sender of a message they received; never their whole address book) learns
  whether that number uses Urgent Ring, and gets its public key. Nothing else (no name,
  masked number, date or device). Lookups are limited per user and per hour; for those limits
  the server keeps, for 48 hours, your install id with a keyed hash of each number you looked
  up (never the number itself). A number that blocked you looks like a number that isn't
  verified. When a message you received says who sent it, your app asks the server only whether
  that number belongs to the install that really sent it.
- **Locations app to app:** sealed on the sender's phone to the recipient's public key
  (X25519, HKDF-SHA256, AES-256-GCM). The Urgent Ring server and the ntfy relay see only
  encrypted data (padded, so its size doesn't show what kind of message it is), the two
  apps' key ids, the time and the size; ntfy keeps it
  for up to about 12 hours. The server keeps a relay log (which install sent to which, and
  when) for 7 days, for abuse limits. Each app remembers the key it first saw for each number
  ("trust on first use"). When that key changes, the app notifies you and **pauses automatic
  sending to that person** until you confirm the new key on the Family screen (you get the
  tap-to-send notification meanwhile). A key change is normal after a reinstall or a new phone,
  but it also happens if someone else verified that number (for example by reading the WhatsApp
  code sent to it); the app can't tell these apart, so check with the person if you didn't
  expect it. The encryption protects your location from the server and the relay as long as the
  key you confirmed is really the other person's. A location from a verified user who isn't
  in your contacts, Location sharing list, accepted requests or QR pairings is shown only as a
  quiet notification, with a Block button.
- **Asking to be added:** a verified user can ask you to add them to your family list. The
  request (their number, name and an optional note of up to 80 characters) is end-to-end
  encrypted to your app. The server stores the encrypted request until it is answered or
  expires (7 days), and the request record (who asked whom, as keyed hashes of both numbers,
  when, and the outcome) for 30 days. When you send a request, the number you ask is sent to
  the server and kept only in that hashed form. Declines are never reported to the person who
  asked. The name in a request is chosen by the person asking, so for someone not in your
  contacts the app shows it as "Calls themselves …" next to their full number, and asks you to
  confirm before accepting. Accepting adds them to your Location sharing list with the Urgent
  Ring app channel: they then get your location automatically when you miss their call (phone
  or WhatsApp). Blocks are kept on the server only as
  a keyed hash of the blocked number, until you remove them.
- **Changing phones:** verifying the same number on another phone moves it there; the old
  phone's key and inbox are deleted and its pending requests are cancelled.
- **Removing it:** Family → Your number → Remove deletes the number's hash and masked form,
  the public key, the inbox and your add-requests from the server, and forgets them on your
  phone. "Delete my server data" (Plans) does the same as part of its wipe. Blocks and
  decline cooldowns that other people set against your number, and timestamp-only abuse
  counters (24 hours), are kept so that removing and verifying again can't reset them. A
  verified identity not used for 365 days is deleted.

## Optional paid plans (Basic and Pro)

Everything above is free. The Basic and Pro subscriptions add automatic WhatsApp and
Telegram messages, which are sent by the Urgent Ring server rather than by your phone.
Subscriptions are bought and managed only through Google Play; we never see your payment
details. While the app is being tested, Basic is free for everyone and nothing is sold in
the app.

- **What is sent to the Urgent Ring server, and when:** the first time you use automatic
  WhatsApp / Telegram or verify your number, or when you buy or restore a plan, a random
  install id; when you buy or restore a plan (or the app finds a subscription you already
  have on Google Play), also the Google Play purchase token (to confirm the subscription
  with Google). After a missed call from a contact you set to WhatsApp or Telegram: your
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

Urgent Ring has no analytics or advertising SDK and no account you must create. Verifying
your number (optional, above) creates a server-side identity for it: the number's keyed
hash and masked form, your app's public key and inbox name, kept until you remove it or for
up to 365 days without use. The app never transmits your calls, contacts or numbers to us or
to any other service, except what the optional paid plans need (above: the chosen contact's
number for WhatsApp, and your own number if you link your WhatsApp) and, if you verify your
number, your own number (to send the code), the numbers your app looks up and the number you
send an add-request to (above; kept only as keyed hashes: lookups for 48 hours, requests for
30 days). Call history (caller numbers, or WhatsApp names, and times), caller rules, the
contacts you selected for location sharing, family push pairings, the automatic-send log and
settings are stored only in a local database on your phone.

Your location leaves your phone only for the contacts you chose, in the ways you chose above:
a text message through your mobile carrier, an end-to-end encrypted message to their Urgent
Ring app (through the ntfy relay, and the Urgent Ring server for verified numbers), a message
you send yourself through your SMS app or WhatsApp, or (paid plans, and the "If they don't
have Urgent Ring" option) a WhatsApp / Telegram message sent by the Urgent Ring server, which
is not end-to-end encrypted. Apart from your location, what else can leave your phone is
listed above: for a verified number, your number (to send the code), your app's public key,
your inbox name, the numbers you look up and add-requests (with their encrypted contents);
for paid plans, the items under "Optional paid plans".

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
end-to-end encrypted message to their Urgent Ring app through the ntfy relay (and, with
verified numbers, the Urgent Ring server), neither of which can read it. To verify your
number, the server passes it and the code to WhatsApp / Meta (or a shared Urgent Ring
WhatsApp number) to deliver the code. Carriers, WhatsApp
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

**Verified number: uninstalling does not delete it on the Urgent Ring server.** Before
uninstalling, open **Family → Your number → Remove** (or Plans → Delete my server data).
This deletes the number's hash and masked form, your app's public key, your inbox and your
add-requests. Otherwise it is deleted after 365 days without use, or when the same number
is verified on another phone. If you already uninstalled, email **contact@ammarsaa.com** with
the verified number; we send a code to that number by WhatsApp to confirm it is yours, then
delete its server data.

Uninstalling (or clearing data) does not tell a paired family member's phone: it keeps the
pairing, including the name and number it holds for you, until they unpair. To remove a
pairing from the other phone too, tap **Unpair** on the Family screen before
uninstalling.

## Children

Urgent Ring is not directed at children and is meant for users aged 13 and over (or the
minimum age of digital consent where you live). We do not knowingly collect data from
children. If you believe a child has verified a number, contact us and we will delete it.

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
