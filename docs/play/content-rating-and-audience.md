# Content rating, target audience and other App content answers, v0.3.0

Play Console: **App content** (and **Policy → App content** for each declaration).

## Target audience and content

- **Target age groups:** select **13-15**, **16-17** and **18 and over**. Do **not** select any
  group under 13.
- **Could your store listing unintentionally appeal to children?** **No.** The listing,
  icon and screenshots are a plain utility (call alerts, Do Not Disturb, family location
  after a missed call), with no cartoon characters, games or child-oriented wording.
- Because no under-13 group is selected, the **Families policy** and Teacher Approved do not
  apply. The privacy policy's "Children" section says the app is meant for users aged 13 and
  over and that we delete a child's verified number on request.
- If Play shows the extra question for apps with 13-17 users: the app has **no ads**, no
  user-generated public content, no chat between strangers. Location is shared only with
  people the user picked (or accepted an add-request from), and a location from a verified
  stranger is only shown as a quiet notification with a Block button.

## Content rating (IARC questionnaire)

- **Email for the rating certificate:** `contact@ammarsaa.com`
- **Category:** **All other app types** (Utility, Productivity, Communication, or Other). Not
  a game, not social/dating, not a news app.

| Question | Answer | Note |
|---|---|---|
| Violence, blood, gore | No | |
| Fear / horror | No | |
| Sexuality, nudity | No | |
| Language (profanity, crude humour) | No | |
| Controlled substances (drugs, alcohol, tobacco) | No | |
| Gambling, simulated gambling | No | |
| Hate speech, discrimination | No | |
| Does the app let users interact or exchange content with each other? | **Yes** | Location alerts and add-requests between users who know each other's numbers. No public posts, no chat. |
| Does the app share the user's current physical location with other users? | **Yes** | Only with contacts the user picked, after a missed call from them; off by default. |
| Does the app allow users to purchase digital goods? | **Yes** | Play Billing `9.1.0` ships in the build and still checks existing subscriptions. Purchase buttons are hidden during testing, but declaring Yes now means nothing changes when prices go live. |
| Unrestricted internet access (e.g. a browser)? | No | Only our API and the ntfy relay. |
| Does the app contain or promote... (weapons, etc.) | No | |

Expected result: **Everyone / PEGI 3 / USK 0** with the interactive elements "Users
Interact", "Shares Location" and "In-App Purchases".

## Ads

- **Does your app contain ads?** **No.** No ads SDK, no `AD_ID` permission, no house ads.
- **Advertising ID:** **No**, not used.

## App access (for reviewers)

- **All or some functionality is restricted?** Choose **All functionality is available
  without special access**, and add instructions:

  > No login is needed. Every feature works without an account. Verifying a phone number
  > (Family screen) is optional and sends a one-time code by WhatsApp; it is only needed for
  > in-app family alerts between two verified users. Location sharing can be tested with the
  > tap-to-send channel or by pairing two devices with a QR code (Family screen, "Paired by
  > QR code" section, Pair).
  > During testing every install gets the Basic plan free (automatic WhatsApp location
  > messages); there is nothing to buy. Pro features are not in this release.

## Other declarations

| Declaration | Answer |
|---|---|
| News app | No |
| COVID-19 contact tracing / status | No |
| Government app | No |
| Financial features | None |
| Health (Health Connect, medical) | No |
| Data safety | See `docs/play/data-safety.md` |
| Privacy policy URL | `https://ammarsaa.github.io/urgentring-dndbypass/` |
| Delete account URL | `https://ammarsaa.github.io/urgentring-dndbypass/delete.html` |
| Full-screen intent | See `docs/play/full-screen-intent-declaration.md` |
| Location permissions | See `docs/play/background-location-declaration.md` |
| SMS and Call Log permissions | Not required: the release build has no `SEND_SMS`, `READ_SMS` or `READ_CALL_LOG` (`SEND_SMS` is in `app/src/debug/AndroidManifest.xml` only). Make sure no active track still holds a build with `SEND_SMS`. |
| Foreground service permissions | See `docs/play/permissions-and-sensitive-apis.md` (`specialUse`) |
