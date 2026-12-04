# Closed testing on Google Play

Before a **personal** developer account can apply for production, it must run
a closed test with **at least 12 testers opted in for 14 days in a row**.
Those numbers are Google's policy for personal accounts created after
November 2023
([Play Console Help 14151465](https://support.google.com/googleplay/android-developer/answer/14151465)).
The policy can change: confirm the current numbers in Play Console (the
closed-test track and the "Apply for production" page show them) before
recruiting.

The operator recruits the testers personally. This page has the message to
send each tester, and the operator's checklist. The whole Play procedure is
[play-store.md](play-store.md); the listing and Console answers are
[play-listing.md](play-listing.md).

Placeholders in `<angle brackets>` are filled in by the operator when sending.
Never commit the real values.

## The message to send each tester

```
Hi! Thanks for helping test muster for Android. Google needs a group of
testers to keep the app installed for 14 days before it can go public.
It takes a few minutes to set up, then almost nothing.

1. Reply with the Google account email you use on your Android phone
   (the one signed in to the Play Store).
2. Wait for me to add you to the test list. I'll tell you when it's done.
3. Open this link on your phone, signed in with that same Google account:
     <OPT-IN-LINK>
   and tap "Become a tester" (accept).
4. Then install the app from the Play Store:
     <PLAY-STORE-LINK>
   (It can take a little while after accepting before the Play Store
   lets you install it.)
5. Open the app, enter this server address and tap Continue:
     https://demo.musterchief.com
   Sign in with the invite I'll send you (registration on the demo is
   closed, so you need the invite). The demo is filled with sample data
   and resets every night, so feel free to click around: nothing you do
   there is kept.
6. Please keep the app installed for the whole 14 days, and open it now
   and then. If too many testers uninstall or leave the test before the
   14 days are up, the count can start over.
7. Feedback of any kind (bugs, confusing bits, ideas): just reply to me.

Thank you!
```

## The operator's checklist

Each step links to where it is already described; this list only orders them
for the closed test.

1. **Create the app** in Play Console:
   [play-store.md, "In Play Console: the operator's list"](play-store.md#in-play-console-the-operators-list),
   steps 1 and 2.
2. **Upload the export key (PEPK)** so Play signs with the existing release
   key: [play-store.md, "One time: enrol Play App Signing (PEPK)"](play-store.md#one-time-enrol-play-app-signing-pepk).
3. **Fill in the listing and App content**, including App access (the
   reviewer instructions for https://demo.musterchief.com):
   [play-listing.md](play-listing.md).
4. **Create the closed-test track and its email list.** Testing → Closed
   testing → create a track → Testers → create an email list and add each
   tester's address as they reply (step 1 of the message). Testers send
   feedback by replying to the operator; if the Console asks for a feedback
   address, give the operator's (in the Console, never here).
5. **Upload the signed App Bundle** to the track and roll it out:
   [play-store.md, "Each release: build and sign the App Bundle"](play-store.md#each-release-build-and-sign-the-app-bundle),
   with the versionCode rules under
   [versionCode](play-store.md#versioncode-one-sequence-for-both-channels).
6. **Share the opt-in link.** Copy it from the closed-test track's
   Testers page into the message
   above as `<OPT-IN-LINK>`, and the Play Store link as `<PLAY-STORE-LINK>`.
   Send each tester their demo invite for https://demo.musterchief.com.
7. **Track the 14-day clock.** Recruit a few more than the minimum in case
   someone drops out. Note the day the opted-in count first reached the
   minimum (outside the repo), check the count in the Console along the way,
   and nudge anyone who leaves. After 14 days in a row at or above it, apply
   for production:
   [play-store.md](play-store.md#in-play-console-the-operators-list), step 7.
