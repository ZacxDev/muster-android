# muster-android

The native Android app for [muster](https://github.com/ZacxDev/muster): a
Kotlin + Jetpack Compose shell that hosts muster's web UI in a WebView, plus
native modules for actionable notifications, bubbles, widgets and live status.
Push goes through [UnifiedPush](https://unifiedpush.org) with a self-hosted
[ntfy](https://ntfy.sh) distributor. No Google Play services, no FCM.

The design is muster's
[`docs/design/android.md`](https://github.com/ZacxDev/muster/blob/main/docs/design/android.md).
This repo follows it.

**Status: Phase 1** (shell and push), **plus the first Phase 2 piece: an
ask's signed buttons.** The app hosts muster's web UI, pairs with muster for a
device credential and a biometric step-up key, and shows muster's push
notifications through UnifiedPush. An agent's question (an attention ask) gets
buttons that answer or dismiss it, each confirmed with the step-up key (below).
Inline reply and the other signed actions are still to come. **Since 0.2.0 it
can be paired with several muster servers at once** (below). Phase 0's spike
results are in [`docs/phase0-results.md`](docs/phase0-results.md).

### What Phase 1 does

- **First run:** asks for the muster server's `https://` origin. The app opens
  only that origin; other `https` links open in a Custom Tab.
- **The shell:** a hardened WebView (no file access, no
  `addJavascriptInterface`) with password sign-in on muster's own page. The
  native container pads for the system bars, cutout and keyboard, because CSS
  `env(safe-area-inset-*)` reads 0 in a WebView (Phase 0, S12).
- **Passkeys:** the WebView runs WebAuthn as this app
  (`WEB_AUTHENTICATION_SUPPORT_FOR_APP`, where the WebView has the feature),
  so muster's passkey sign-in and its "Confirm it's you" passkey work in the
  shell. Android uses a passkey only if the server lists this package and the
  signing certificate in `/.well-known/assetlinks.json`, and the server's
  WebAuthn backend must accept the app's origin,
  `android:apk-key-hash:<unpadded base64url SHA-256 of the signing cert>`.
  For the release certificate below that is
  `android:apk-key-hash:9mAiKkY2M_bmWoehcB2eyGI2S6Rkno4J00uBca0g9eY`. A
  debug-signed build has a different certificate, and so a different origin:
  it cannot use passkeys against production. AGP's debug key is a throwaway
  generated per machine (per CI runner), so 🔴 never add a debug key's hash to
  production's `assetlinks.json` or `GOTRUE_WEBAUTHN_RP_ORIGINS`.
  Passkey autofill (conditional mediation) does not work in a WebView.
- **In the shell:** back follows the WebView's history; `<input type=file>`
  opens the system picker and hands the page `content://` URIs only; muster's
  `alert`/`confirm` are native dialogs. A URL the shell cannot parse is
  refused, never waved through.
- **The microphone (dictation):** the page gets audio capture only when the
  request comes from exactly the muster origin and asks for audio alone;
  camera, MIDI, protected media and every other origin are denied. The app
  asks Android for RECORD_AUDIO the first time the page wants it. When
  Android answers "no" without a rationale after an earlier ask (it showed no
  prompt after "Don't allow", or the user dismissed its prompt twice; the app
  cannot tell which), a dialog says the microphone isn't allowed and offers
  the app's settings page instead of a silent refusal.
- **The bridge:** `musterApp`, a `WebViewCompat.addWebMessageListener`
  restricted to the exact origin, main frame only. It understands the
  messages muster sends, `pair`, `open-notification-settings`, `back-claim`
  and `open-external`, and `touch-start`, which the app's own pull-to-refresh
  script sends (below). `open-external`
  (`{"type":"open-external","url":"https://<muster host>/apps/7"}`) opens a
  server app's page in the system browser with `ACTION_VIEW`, never in the
  WebView, and only for muster's exact origin and the path `/apps/<digits>`,
  with at most one query, `?ref=<ref>` (`[A-Za-z0-9_-]{1,64}`, checked raw):
  no other query, no fragment, user info, port other than the origin's,
  encoded character or dot segment. Anything else is refused and logged, and nothing opens.
  It opens only within 2 s of a `touch-start` (a real touch on the page), at
  most once per 2 s, and never when this app is itself among the link's handlers.
- **Which messages the app understands:** a document-start script (the exact
  origin, main frame only) defines `window.musterAppMessages`, a frozen
  array of the message types above. muster's page detects a message with
  `window.musterApp && Array.isArray(window.musterAppMessages) &&
  window.musterAppMessages.indexOf('open-external') !== -1`, never with an
  app version. An older app has no list, which reads as "not supported".
- **Pull to refresh:** pulling down at the top of a page reloads it, with a
  spinner in muster's colours until the page finishes (15 s at most). A pull
  refreshes only when nothing under the finger can still scroll up. The
  WebView's own scroll position cannot tell: muster's agent page scrolls its
  chat log inside a document that does not scroll. So a document-start script
  (`WebViewCompat.addDocumentStartJavaScript`, the exact origin only, main
  frame only) reports at each `touchstart` how far the document and the
  scrollers under the finger are scrolled, and whether the finger is on an
  overlay (a sheet, a dialog, the open sidebar) or on something that takes its
  own drags, and whether a non-empty text field has focus:
  `{"type":"touch-start","doc":"k3x9q2","seq":3,"doc_top":0,"inner_top":null,"owner":"page","editing":false}`.
  `doc` and `seq` name the gesture (a random id per document, and its count
  of gestures); the app counts DOWNs the same way and uses a report only for
  the gesture it describes, so a late one never decides the next pull. It
  carries scroll offsets, that count and the `editing` boolean only: no text,
  nothing typed, no URL, and nothing goes back to the page. A pull never
  reloads while a text field (input, textarea, contenteditable) has text in
  it. A sideways swipe (a chip row), a second finger, the terminal and a
  mirrored session (their path segments decoded first) never refresh. A
  WebView without document-start scripts never refreshes.
- **Pairing:** Account → Devices → **Pair this phone** hands the app a
  one-time code; the app asks you to confirm, re-checks the code's expiry,
  makes the step-up key, and redeems the code at `POST /api/device/pair`.
  Re-pairing redeems first and removes the old pairing only once the new one
  exists. When muster wants a fresh proof before it pairs a step-up key (403
  `stepup_proof_required`, the code not spent), nothing changes on the
  phone: no read-only pairing, the old pairing and its key kept, and the app
  says to confirm on Account → Passkeys first.
- **The step-up key:** EC P-256 in the Android Keystore, a fresh strong
  biometric on every use, destroyed by a new enrolment. A phone without a
  strong biometric offers a biometric-or-PIN key, which muster accepts only
  if its PIN-key policy is on; otherwise the phone pairs read-only. A
  software-only key is never sent. The app never falls back from one kind to
  the other without saying so.
- **The credential:** stored only in a DataStore file sealed with AES-256-GCM
  under a Keystore key, in `noBackupFilesDir`, with backup off.
- **Push:** UnifiedPush through the ntfy app. The app registers with muster's
  VAPID key, checks that the endpoint's host is exactly the operator's push
  host (else it says how to set ntfy's default server), and registers the
  endpoint with muster, which sends it a test push first.
- **🔴 Only decrypted pushes are trusted.** ntfy does not check VAPID on
  `up*` topics, so the app drops every message it could not decrypt before
  reading it. Then payload v2 (at most 3993 bytes, one 4096-byte encrypted
  record) is parsed strictly.
- **Notifications:** muster's own lines, drawn whole (BigTextStyle): WHO and
  WHERE for most events, a waiting session's summary line included; the
  question and its options for an ask or a held question, on the lock screen
  too (muster's operator decision "Full text always"). An ask is
  `VISIBILITY_PUBLIC`; everything else is `VISIBILITY_PRIVATE` with a public
  version of the same lines. On the Asks and approvals or Tasks channel;
  `resolved` cancels by tag; a re-push marked `update` (an ask's suggested
  replies arriving) replaces the notification without alerting again; with
  nothing showing any more it is posted silently, never dropped.
  POST_NOTIFICATIONS is asked for right after pairing.
- **An ask's buttons (signed actions):** payload v2's `actions` name each chip
  (the asker's options, then the suggested replies) by index into `ask`. Only
  the ask's own options become buttons, at most two in muster's order, plus
  **Dismiss**. A suggested reply never becomes a button, whatever the option
  count: it stays in the notification's text and on the ask's page. A
  free-text ask with no options gets Dismiss alone. A tap
  opens the invisible step-up activity (`PendingIntent.getActivity`, straight
  to it): from the lock screen it asks for the unlock first, then
  `POST /api/device/challenge`, then a BiometricPrompt whose description is
  the exact answer, signing `muster-device-action-v1` / nonce / action / ask
  id / the answer's sha256 with the step-up key (a strong biometric, or the
  PIN for a biometric-or-PIN key). Nothing is sent without that confirmation.
  A **step-up confirmation card** (muster's Confirm / Refuse card for a
  decision a machine's session asked to make as you) is decided this way with
  one tap: its challenge carries the card's own text (`confirms`), and the
  prompt's title names the answer (`Answer "Confirm" to this request?`) and
  its description is that text, cut to 1,000 characters with a visible marker.
  The text is shown, never signed. A **connector request** (an agent asking
  for a connector such as `github`) gets **Approve** and **Deny** the same
  way (`connector_approve` / `connector_deny`, no text): the prompt is titled
  "Approve this connector request?" or "Deny this connector request?" and its
  description is muster's `confirms` (who asks for which connector, and why);
  the signed action is the Connectors tab's own decision. Its notification is
  `VISIBILITY_PUBLIC` like an ask's. A connector push without `actions` (an
  older muster, or a team's request) is the plain notification it was.
  An **officer's draft** (a post or a reply awaiting approval) whose card
  carries `draft` (0.4.7; the app advertises `draft_media` when it registers
  for push, and on start re-sends its stored registration to every server
  whose recorded capabilities differ, so muster learns it after an update) is
  drawn first with no button. An expedited WorkManager job (it outlives the
  push's process and waits for a network, so Doze delays the card rather than
  failing it) reads the draft's whole text and its one image through the card
  (`GET /api/device/decisions/{id}` and `…/media/{sha256}`), hashes both, and
  only when every hash is the push's redraws it in place, silently: the image
  over the whole text in a custom expanded view (a text-only draft in
  BigTextStyle), with **Approve** / **Reject**. Only the load its own push
  started may redraw it. On a lock screen that hides sensitive content it
  shows the card's text only, with no image and no button (the drawn
  notification is private; its public version is the card's text). Each tap
  goes through the step-up prompt, whose description is the card's whole
  text, and signs the answer together with the two hashes it drew
  (`muster-shown-v1`), so muster approves exactly what was on the screen. A
  draft that could not be read, checked or decoded keeps no button; its tap
  opens the card to review it.
  The app builds the signed message itself and refuses a challenge whose
  message differs. A refusal (an expired challenge, a 4xx, no network) is
  written into the notification, buttons kept so the user can tap again; a
  question already answered or gone loses its buttons and says so; a sent one
  is removed. A tap that ends unsent on the phone (the unlock cancelled or
  not done within a minute of asking, muster not answering the challenge,
  the prompt interrupted, another button tapped first) says why in the
  notification, buttons kept, but only while that notification is still
  showing: such a reason never posts a new one. A prompt the user cancels
  leaves the notification exactly as it was. A second tap is refused
  ("Finish the open confirmation first") only while a challenge is in
  flight, the prompt is open or an answer is being sent; otherwise it takes
  over. Logcat tag `MusterStepUp`
  traces each attempt's phases (never a token, nonce, signature or answer).
  A phone paired read-only gets no buttons. The inline-reply
  Answer (`input`) is ignored like an unknown action (it needs the held-reply
  flow, not built); tapping the notification still opens the question's page.
- **Phone settings** (long-press the launcher icon, or long-press the server
  switcher): the muster servers, and for each its pairing, step-up key, push
  state, unpair and remove.
- **Opening (0.1.2):** the launcher shows the home page's last frame until
  the live page paints over it. The frame is a JPEG of the board, so it is a
  new copy of board text at rest: app-private, in `noBackupFilesDir` (never
  backed up), never shown on the lock screen, home page and same server only.
  It is deleted when any page lands on sign-in, when the home load lands
  elsewhere, on unpair, when muster ends the pairing, on change server, and
  when it is more than 24 hours old. While it is up it swallows taps and shows
  a loading bar; it goes when the page has painted, on any page finish or
  main-frame error, and after 5 seconds whatever happens. The WebView's
  background is muster's dark background, not white. Leaving the app flushes
  the WebView's cookies to disk, so a sign-in survives the process being
  killed right after it.
- **Background refresh (0.1.2), paired phones only:** a WorkManager job every
  15 minutes (network connected, battery not low) reads `/api/device/config`
  with the device credential, so a pairing muster ended is dropped, and
  starts Chromium in that process, so an open while Android still keeps the
  process is a warm start. It is scheduled only once the phone is paired, and
  cancelled on unpair, on revocation and on change server; a run that finds
  the phone unpaired cancels it and starts no Chromium. A shown push starts
  Chromium too. Nothing renders or fetches muster pages in the background:
  the pages need the session cookie, which stays in the WebView. Its cost
  per run: [docs/background-refresh-cost.md](docs/background-refresh-cost.md)
  (emulator only; battery and memory pressure on a real phone unmeasured).
- **Startup timing (debug builds):** `adb logcat -s MusterStartup` logs each
  cold-start phase in ms since the process started, and the page's
  Navigation and Paint Timing. Every build reports "Fully drawn" when the
  first muster page is on screen.

### Several muster servers (0.2.0)

The app can be paired with more than one muster server at once: a separate
muster deployment at its own URL, with its own account. The design is muster's
[`docs/design/multi-tenant.md`](https://github.com/ZacxDev/muster/blob/main/docs/design/multi-tenant.md),
phase 3. Nothing on the server changes.

- **Adding a server:** the switcher's **Add server** asks for the other
  server's `https://` address, then opens it in the shell. Sign in there, open
  Account → Devices and tap **Pair this phone**: the usual pairing, which gives
  that server its own device credential and step-up key. A pairing code pairs
  only the server whose page sent it (the bridge's origin selects the server),
  and two servers never share an origin. A second server needs an Android
  System WebView with profiles (`MULTI_PROFILE`); on an older one the app asks
  you to update it and keeps the first server working.
- **The switcher:** a bar above the page shows the server in view, by colour
  and label (its host). Tap it for the list of servers, **Add server** and
  **Manage servers**; pick another server to switch. A long press opens
  server management. The server in view is kept across restarts.
- **Separate sign-ins:** each server's pages load in its own WebView profile
  (own cookies, storage and service workers), so switching never carries one
  server's session to another, and switching back finds it still signed in.
  The server that was there before the upgrade keeps the default profile, and
  so its sign-in.
- **Notifications from every server:** each server registers its own
  UnifiedPush instance (the pre-upgrade server keeps instance `default`, so
  its registration keeps delivering with no re-registration). Every
  notification shows its server's label as its subtext, on the lock screen
  too, and its colour. Each server has its own channel group (mute one server
  in system settings); the pre-upgrade server keeps the `asks` and `tasks`
  channel ids and their settings. Tags are `<server>:<tag>`, so the same ask
  number on two servers is two notifications. A tap switches to that server
  and opens the item there; an ask's button is signed with that server's
  step-up key and sent to that server only, never to the server in view.
- **Manage servers:** each server's phone settings (pairing, step-up key,
  push, unpair), and **Remove this server**, which ends the pairing on that
  server (`DELETE /api/device`, best effort), drops its push registration,
  step-up key, sign-in, notifications and channels, and touches no other
  server.
- **Upgrade:** on the first start of 0.2.0 the existing pairing becomes the
  first server, with nothing re-paired. The servers live in `tenants.sealed`
  (sealed like the credential, under the same Keystore key); the old
  `device.sealed` is read once for that and then deleted, so no second copy
  of the credential stays on disk. There is no downgrade path: Android
  refuses a lower versionCode over a release build, and an uninstall wipes
  the app's data.
  Ask buttons on notifications drawn by 0.1.5 stop working after the
  upgrade (they carry no server, so they are refused and send nothing):
  dismiss those notifications; new ones work.

### Each server's name and logo

A muster can say what it is called and show its logo
(`GET /api/instance`, public, no credential:
`{"name": …, "logo": {"url", "icon192", "icon512", "etag"} | null}`). The
app shows them so servers are told apart at a glance.

- **Where:** the switcher bar shows the server's display name and logo,
  and still the two things the server cannot choose: its host (beside a
  display name) and its colour dot (picked by this app, beside the logo).
  The switcher's menu shows each server's name and logo with its host under
  the name; server management shows the name, logo and full address. Two
  servers that publish the same name and logo therefore still differ in the
  bar by host and colour. A server can make its name and logo look like
  another's; it cannot change its host or its colour.
  On notifications the logo is the **large icon**, on the lock screen too;
  the small icon stays the app's, and the subtext stays the server's host.
- **When:** read when a server is added, once per app start, and by the
  background job, each in the background; nothing waits for it. A read is
  skipped while the last answer's `Cache-Control: max-age` holds (an hour
  without one, a week at most). The icon (`icon192`, else `url`; `icon512`
  is not used) is downloaded only when the logo's `etag` changed, and kept
  per server in `noBackupFilesDir/brand/<server>/`, named by that etag. A
  push's `icon` and `icon_etag` are not read: a new logo shows after the next
  read (app start, server add, or the background job).
- **🔴 Fallbacks:** a muster without the route (`404`) has no branding, and
  any stored for it is dropped; a network failure or another status keeps
  what is stored, and that server is not read again (unforced) for an hour;
  every branding call ends within 20 s; in the background job branding is
  read last, after the pairing checks, so it never delays a revocation. A
  `null` logo, an icon that is refused (below), or no stored icon yet, is
  the colour dot and no large icon.
- **🔴 What is fetched:** from the server's own origin only. An icon
  reference is a path resolved against the server's address, or a URL with
  exactly its scheme, host and port; anything else (another host, `//host`,
  another port or scheme, user info) is refused before any request.
  Redirects are not followed; no cookie or credential is sent. An icon is
  accepted only as `image/png`, at most 1 MiB (by `Content-Length` and by
  counting the read), with a PNG signature and a declared size of at most
  2048 px a side, and is decoded subsampled to at most 256 px. A display
  name loses control and format characters and is cut to 64 characters.
- **🔴 Per server:** a server's branding is stored under its own id and
  bound to the origin it was read from; one server's logo or name is never
  shown for another. Removing a server deletes its branding.

### A server behind a sign-in gate

A muster can sit behind a sign-in gate at its edge: an SSO proxy that sends a
browser to an identity provider before muster's own page. Until now the
gate's redirect left the muster origin, so it opened in a Custom Tab: the
gate's cookie landed in the browser and the shell never reached muster.

- **The server says which origins its sign-in passes through:**
  `GET /api/device/web` answers `{"sso_origins": ["https://…", …]}`. It takes
  no credential (it is read before the first sign-in, so before pairing), so
  the edge must leave `/api/device/` ungated, which the device tier needs
  anyway. The user never types the list.
- **When:** Add server reads it before the new server's first page (5 s at
  most), and a shell the user opens re-reads it in the background; a change
  rebuilds that server's shell. The rebuilt shell does not read again, and a
  change rebuilds a server's shell at most once a minute (a later change
  applies to the next shell), so a server whose answer flips cannot loop the
  page. 🔴 Only a `200` replaces the stored list: a `404` (a muster without
  the route), any other status, a redirect or a network failure keeps what is
  stored, so a new server has none until a `200` names some, and a blip never
  drops a working sign-in.
- **What they get: a load, nothing else.** Those origins load in that
  server's WebView, in its own profile, so the gate's and the provider's
  cookies stay with that server. 🔴 The bridge, the document-start scripts,
  the microphone, native dialogs, the file picker, passkeys and upload routes
  stay on the muster origin exactly. Only bare `https` origins are kept (no
  path, query or user info), never the muster origin itself, at most 8. Any
  other origin still opens in a Custom Tab.
- **Every main-frame load is checked, POSTs too.** A form POST does not pass
  the WebView's link check, so the shell also stops any main-frame document
  that starts on an origin it would not load. Frames inside a page (a
  provider's captcha, say) are not judged as navigations; they load normally.
- **🔴 Listing an identity provider moves EVERY link to it into the WebView.**
  A listed origin is listed for the whole server, not for the sign-in step:
  any link a muster page shows to that origin (a repository, a profile, a
  chat) opens inside the shell, in the server's profile, not in a Custom Tab.
  List only the providers the sign-in needs, ideally one; a provider whose
  links appear all over the board (a code host, say) is a poor choice when
  another one the gate accepts would do.
- **Passkeys stay muster's.** WebAuthn is a WebView-wide setting, not a
  per-origin one, so the shell switches it each time a main-frame document
  starts: on for the muster origin, off for any other. A sign-in page
  therefore has no `PublicKeyCredential` and cannot run a ceremony through
  the app; use the provider's other sign-in methods. Limit: the switch is
  made at document start, so it follows the main frame; a frame of another
  origin inside a muster page would see the muster page's setting (muster
  embeds none).
- **The gate's cookie expires** (the proxy's cookie lifetime). muster's htmx
  requests and its event stream then get the gate's redirect or 401 and
  would stall silently. A document-start script (muster origin only, servers
  with a sign-in list only) answers an htmx send error, an htmx 401 or a
  closed event stream by fetching `/manifest.webmanifest` with
  `redirect: "manual"`. muster serves that file without its own session, so
  only the GATE can turn it into a redirect or a 401; then the page reloads
  into sign-in, at most once per 30 s. A probe that fails on the network does
  nothing. 🔴 The edge must keep `/manifest.webmanifest` gated, or the probe
  never fires. A page landing on a sign-in origin deletes the home-page
  picture (`ShellSnapshot`), as muster's own sign-in page does.
- **🔴 Not every provider works in a WebView.** Some providers' OAuth policy
  refuses sign-in from an embedded WebView (Google's answers
  `disallowed_useragent`), and an emailed login link opens in the mail app's
  browser, not the shell. Sign in with a provider that allows a WebView and
  advertise that provider's origin.

### Signing in on a computer with this phone

muster's "Sign in with the muster app" shows a QR code on the computer, for
`https://<host>/auth/qr#mqr_<code>`. Its page on an Android phone offers
**Open in the muster app**, a link naming this package:
`intent://<host>/auth/qr#Intent;scheme=https;package=dev.zacx.muster;S.dev.zacx.muster.QR_CODE=<code>;…;end`.

- **No App Links.** The servers are the user's own, so no host can be
  verified for this app; the filter (`QrHandoffActivity`: VIEW, BROWSABLE,
  `https`, any host, path `/auth/qr`) is not `autoVerify`. It does not need
  to be: the link names the package, and Android checks a web link's domain
  only when the intent names no package. A plain link to `/auth/qr` still
  opens in the browser.
- **Only a server already on this phone.** The app opens
  `https://<host>/auth/qr#<code>` in that server's shell (switching to it)
  only when the link's origin (scheme, host and port) is one of its servers,
  the path is exactly `/auth/qr`, and the code is `mqr_` and
  `[A-Za-z0-9_-]`, at most 128 characters (`QrHandoff`). An unknown server
  opens the app with a short notice; anything else just opens the app. The
  page then takes over: it reads the fragment, and approving asks for
  step-up as any confirmation does.
- 🔴 **The code is a sign-in secret.** It is never logged, reaches the page
  only as the fragment (which no request carries), and a launch from Recents
  never replays it.

### 🔴 Uploaded files

muster serves uploaded bytes on its own origin, which is where the bridge
answers. muster #207 serves them sandboxed (`Content-Security-Policy: …
sandbox`, `nosniff`, and every non-image as a download), so the shell loads
`/tasks/{id}/attachments/…`, `/uploads/{id}/file` and `/f/{id}`
(`AttachmentGate.SANDBOX_CONFIRMED`, a compile-time switch, **on**). 🔴 That
holds only for a muster at #207 or later; with the switch off, the shell
refuses those routes everywhere, thumbnails included. Either way, a
notification tap or a launch path never opens one.

🔴 With the switch on, the app trusts muster's headers and does not check
them (no app-side check is robust: a page can `pushState` to any URL). A
muster older than #207, or a regression in its sandbox headers, would let an
uploaded HTML file's script run on muster's origin with everything the app
grants that origin: the bridge (a `pair` for someone else's account) and the
microphone, which the app grants muster's page without a prompt once it holds
`RECORD_AUDIO`.

A download (a response served as `Content-Disposition: attachment`) is handed
to the browser in a Custom Tab with its URL only: no cookie, no credential.
The browser may ask you to sign in to muster there.

### The home screen widget

One resizable widget in muster's own look: "does anything need me?" at 2×1, and
from 4×2 up tabs for an overview, the chief's work, sessions, asks and pages.
**Tabs change with a tap.** Several of these widgets in a launcher's stack may be
swiped between; that depends on the launcher and is not confirmed on a real phone
yet. The Chief and Pages tabs need a muster server with ZacxDev/muster#1662 in it,
which is not released yet; on an older one they say that it needs an update. What
it can read and show, when it reads, and what a tap may do:
[docs/widget.md](docs/widget.md).

### Not in Phase 1

Inline reply and the signed actions other than an ask's (Phase 2), bubbles (Phase 3), live
status (Phase 4), the in-app updater and the update channel (Phase 5). No
release has been published.

## Facts that are fixed

- **Package name: `dev.zacx.muster`.** It is permanent: it is fixed at first
  install and at developer-verification registration. Never change it.
- **minSdk 30, targetSdk 36** (planned 37). compileSdk is 37, because current
  AndroidX releases require it. compileSdk does not change runtime behaviour.
- **No server address in this repo.** The app asks for the muster URL on
  first run.

## Layout

| module | what |
|---|---|
| `app` | the application: manifest, the launcher activity (server URL, shell, phone settings), the UnifiedPush service, wiring |
| `core/model` | pure Kotlin: payload v2 and its parser, the action-id table, the action policy, the attachment gate |
| `core/net` | pure Kotlin: the `/api/device/...` client (OkHttp, no redirects), the signed message and the challenge → action flow, the `/api/instance` branding client (same origin only) |
| `core/auth` | pairing, the step-up key and its policy, the sealed credential store, the muster servers (`Tenants`: one pairing each) |
| `feature/shell` | the WebView: origin policy, navigation, bridge, insets, pull to refresh, one WebView profile per server |
| `feature/push` | the push handler (decrypted-only), which server a push is for, the push-host check, registration |
| `feature/notify` | channels and drawing notifications |
| `feature/stepup` | the invisible step-up activity: unlock, challenge, BiometricPrompt, the signed ask action |
| `feature/widget` | the home screen widget (Jetpack Glance), the summary it reads and keeps, the New task screen |

The rest of the design's layout (`core/data`, `bubble`, `live`,
`update`, `build-logic`) arrives with the phase that needs it.

### The icons

Every icon is muster's mark, the lowercase "m on three feet" from muster's
brand pack (muster `docs/brand.md`), converted by coordinate transform
only, never redrawn; each file's comment names the pack file and the
transform:

| file | what |
|---|---|
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | the adaptive icon's foreground: the mark in brass, off-white and violet, centred, 31.76dp at its farthest from the centre (the safe zone is 33dp) |
| `app/src/main/res/values/ic_launcher_background.xml` | the background: the pack's ground, navy `#110F1C` |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | the themed icon (Android 13+): the mark as one silhouette, the ring hollow |
| `feature/notify/src/main/res/drawable/ic_stat_muster.xml` | the notification small icon: the white mark, placed like muster's `badge-72.png` |
| `docs/play/` | the Play Store icon and feature graphic, rendered from the pack's SVGs in `docs/brand/` by `scripts/render-play-art` |

`LauncherIconTest` renders each icon and checks the mark's geometry, its
colours and their contrast with the ground, the safe zone and the ring's hole.

## Building

The toolchain comes from the Nix flake: JDK 17, plus an Android SDK built by
nixpkgs' `androidenv`. Nothing is installed globally.

```sh
nix develop                 # JDK 17 + SDK (platform 37.0, build-tools 36.0.0)
./gradlew test              # unit tests (JVM; notifications on Robolectric, API 30 and 34)
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease   # the UNSIGNED release APK
./gradlew bundleRelease     # the UNSIGNED release App Bundle, for Play
scripts/tests/sign-release-test.sh   # the signing script, with a throwaway key
scripts/tests/sign-bundle-test.sh    # the bundle signing script, likewise
```

`nix develop .#spikes` adds the emulator, x86_64 `google_apis` images for API
35, 36 and 37.0, and `ntfy-sh`. It is several GB. The flake accepts the
Android SDK licence on your behalf (`android_sdk.accept_license`); read it
first.

Without Nix, any JDK 17 and an Android SDK work. The Gradle wrapper pins
Gradle and checks the distribution's sha256.

CI (`.github/workflows/ci.yml`) runs the unit tests and builds a
**debug-signed** APK on every push and pull request. The debug key is the
throwaway one AGP generates on the runner. **CI uses the GitHub runner's
Android SDK and a Temurin JDK 17, not the flake**: the flake would download
the SDK on every run. compileSdk is pinned in Gradle and build-tools by the pinned AGP version, and AGP
installs them on the runner if they are missing. The workflow's actions are
pinned by commit SHA.

## Signing (read this before any release)

- **The release signing key is not in this repo, and never will be.** The
  operator generates it **offline** with `keytool`, keeps it offline, and
  keeps an encrypted backup in a second place. Losing it means no update can
  ever be installed over the app.
- **GitHub Actions never holds the release key.** Releases are built,
  signed and published by the homelab Tekton pipeline on a tag push (see
  [RELEASING.md](RELEASING.md)); the key is mounted only into its signing
  step. Signing is `scripts/sign-release <unsigned.apk> <keystore> <alias>
  <cert-sha256>`: zipalign, `apksigner` with the v2 and v3 schemes, then it
  refuses the output unless both verify and the certificate's SHA-256 is the
  recorded one. `APK_SHA256=<hex>` also checks the unsigned APK first.
- `.gitignore` refuses every keystore and signing file (`*.jks`,
  `*.keystore`, `*.p12`, `*.pk8`, `keystore.properties`, …). Do not force-add
  one.
- Record the release certificate's SHA-256 fingerprint. Developer
  verification needs it. The release certificate (alias `muster-release`,
  RSA 4096) is:

  ```
  f660222a463633f6e65a87a1701d9ec862364ba4649e8e09d34b8171ad20f5e6
  ```

## Distribution

The signed APKs are attached to GitHub Releases, so
[Obtainium](https://github.com/ImranR98/Obtainium) works too. Updates are
planned to come from a self-hosted over-the-air channel and an in-app updater
(Phase 5), which must stay out of the Play build.

### Google Play

The app is also published on Google Play (the operator's decision; it
supersedes "no Play Store build" in muster's design doc). Play App Signing
uses the **existing release key**, so the Play build has the same certificate
as the sideloaded APKs, and the `apk-key-hash` origin and `assetlinks.json`
do not change. Everything is in [`docs/play-store.md`](docs/play-store.md):
enrolling the key with PEPK (`scripts/play-export-key`), building and signing
the App Bundle (`./gradlew bundleRelease`, then `scripts/sign-bundle`), the
versionCode plan, the no-self-update rule for the Play build, the
permission answers and the Console checklist. The
[privacy policy](docs/privacy-policy.md) and the
[store listing draft](docs/play-listing.md) are beside it.

## Spikes

The Phase 0 spike app (the biometric step-up from a notification action, S3
and S4; lock-screen privacy, S11; WebView insets, S12; a local ntfy check, S9)
was removed in Phase 1. It is kept at commit
[`f652f32`](https://github.com/ZacxDev/muster-android/tree/f652f3256bbe487e9babb467e5f509a41ef54068/spikes),
the one muster's design doc cites. Results are in
[`docs/phase0-results.md`](docs/phase0-results.md).

## License

Not yet chosen.
