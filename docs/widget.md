# The home screen widget

One widget. Small, it answers one question; from four cells by two it has five
tabs: everything muster would tell you, and a tap goes straight to it.

| Size | What it shows |
|---|---|
| 2×1 | How many things need you |
| 2×2 | Who is asking, what, and how long it has waited |
| 4×1 | How many need you, are working, have finished; each number opens its list |
| 4×2 | The tabs, with the time under what they hold; the overview as four tiles |
| **4×3** (as it is first placed) | The tabs, and a heading over each: what it holds, when that was read, New task, Refresh |
| 4×4 and taller | More rows, and why the first question is asked |

**Every size, in every state, says when it was last updated, with the weekday**
(a widget whose app was stopped is never drawn again to add it), and with several
servers whose it is. When space is short, or the phone's text is large, other
things go first. Answer buttons are drawn only under a question that is there to
read in full, and only all of its options together. One button stands out at most.

## The tabs

| Tab | What it holds | Its count | Its heading opens |
|---|---|---|---|
| Overview | One line for each of the others; a tap on it goes to that tab | | muster's home page |
| Chief | Everything your chief has in flight (the overview says how many need a look): what needs a look (it waits, failed, got stuck or went quiet), what is worked on, queued and finished, in the server's order | what is in flight | the chat with your chief |
| Sessions | Every session that works, then those that went quiet | both | your sessions |
| Asks | Everything that waits for you. The first is on a card with its answers, where there is room for all of it | what needs you, in the accent | your asks |
| Pages | The pages that changed last, the newest first | all pages | your pages |

- **Each row opens exactly its own thing**, by the path the server gave it, and
  every row is at least 48 dp high. A tap beside the rows opens the whole list.
  No tap only brings up what the app showed last.
- **The first tab** is chosen when the widget is placed, with the server if there
  are several, and can be changed there later (hold the widget, then its settings).
- **Changing the tab** draws what the phone already has. It asks no server
  anything. Each placed widget is on its own tab, and stays there through a
  restart of the launcher or the phone and an update of the app.
- **A tab says why it is empty.** "Nothing" only when the server said so at a
  good and recent read. A server that is too old for a tab: that it needs an
  update (right after an update of the app: that it comes with the next one,
  until the server was asked). Something that is turned off there, or could not be read: that it is
  not known.
- A list holds at most what the server sends (10 questions, 30 sessions) and 30
  of the chief's items and pages. When there is more, the last row says how many
  there are and opens them all.

### Why the tabs are tapped, not swiped

Android gives a widget two gestures, a tap and a vertical swipe. Sideways
belongs to the home screen, which changes its page with it:
[App widgets overview, "Gestures"](https://developer.android.com/develop/ui/views/appwidgets/overview#gestures).
Nothing that a widget can be built of takes a sideways swipe:

- `RemoteViews` has no pager and no list that scrolls sideways
  ([collection widgets](https://developer.android.com/develop/ui/views/appwidgets/collections)
  scroll vertically, and its stack of cards is flicked up or down), and a view of
  one's own is not allowed in it.
- Glance has `LazyColumn` and no row that scrolls. The snap scrolling that it gained
  (1.3, Android 17 and later) is
  [vertical too](https://developer.android.com/develop/ui/compose/glance/build-ui#snap-scrolling).

So the tabs are large taps over the whole width.

**On a Samsung phone the launcher itself may give the swipe**, with a
[stack of widgets](https://www.samsung.com/us/support/answer/ANS10000945/), which
Samsung says is swiped left and right:

1. Place the widget. Its first screen asks which tab it opens on: choose one.
2. Hold the widget, tap "Create stack", and add the muster widget again, once for
   each tab you want, each with another tab chosen.

Each widget in the stack keeps its own tab.
⚠ **Not confirmed on a phone yet.** Samsung's page does not say whether widgets of
other makers' apps can be stacked, or whether the first screen is shown for one
that is added to a stack. If it is not, tap the tab on the widget instead.

## Its look

The widget is a piece of muster, so it takes nothing from the wallpaper and
nothing from the phone's light or dark mode: muster is dark only
(`internal/ui/theme.go` in [ZacxDev/muster](https://github.com/ZacxDev/muster)).

| What | Value | Where it comes from in muster |
|---|---|---|
| Colours | `res/values/colors.xml`, by muster's names | `web/css/tokens.css`, the `.dark` block |
| Surface | `s1` inside a `line` hairline | the sidebar |
| Tabs | the open one bright, with a 2 dp line in the accent; the others muted | `internal/ui/tabs.go`, `tabClass` |
| Counts | accent when it waits for you, else `s2` | `nav_tabs.go` `navTabCount`, `asks_list.go` `AsksPillClass` |
| Type | 14, 12 and 11 sp; medium for titles | Tailwind's `text-sm`, `text-xs`, and `text-[11px]` |
| Buttons | radius 8; accent, or an `edge` outline | `asks_list.go`, `AsksPrimaryButtonBase`, `AsksSecondaryButtonClass` |
| Cards | radius 12, `bg` inside a `line` hairline | `session_card.go`, `sessionCardBlockClass` |
| Dots | working: accent; waiting: a ring; quiet: grey; queued: a ring; finished: a tick | `session_card.go` `sessionCardDotClass`, `theme.go` `glyphSVG` |
| Icons | chief, session, ask, page; home | `web/badge-src/*.svg`; `host_icons.go` |

The widget's own corners are the phone's (Android 12 and later), or the launcher
would cut them. Android asks for 48 dp where muster's own targets are 44.
`WidgetLookTest` holds the colours to muster's and every pair that is drawn to
WCAG AA.

## What it can read and show

The phone's device credential may read one short summary from each server
(`GET /api/device/state?include=chief_work,pages`): the counts; the first line of
each open question and the reason the agent gave for it (up to 280 characters); the names
of your sessions and whether each is working, quiet or finished; the titles of
what your chief has in flight, who works on each and its state; the titles of the
pages that changed last, and when; and how many new messages your chief has.
**Never a chat, never what a page says, and it can change nothing.**

- **Numbers only.** On the server's own page (Account → Devices) you can set a
  phone to numbers only. The server then sends no names, no titles and no
  questions. The app has no switch for it, only a link to that page (Phone
  settings → What this phone may read), so that whoever holds the phone's
  credential cannot turn the names back on. **It takes effect at the phone's next
  read**: a phone that is offline goes on showing the names and titles that it
  has until it reaches the server again. For a phone that is lost, end its pairing
  too, and count what it last read as seen.
- **Anyone who can see your home screen can read it**, on whichever tab it was
  left, and can change the tab. Android has no way for a
  widget to hide its text. It is therefore declared for the home screen only,
  and from Android 16 as `not_keyguard`, which keeps it off the lock screen.
- **What is kept on the phone:** the last summary of each server that a widget
  shows, and when it was read, encrypted with the same Keystore key as the
  pairing, in storage that is never backed up. It is deleted when the phone is
  unpaired, when muster ends the pairing, when the server is removed and when no
  widget shows that server any more. Unpairing deletes it before the server is
  even asked. A summary read under one pairing is never
  shown under another. Beside it, unencrypted because it says nothing about you:
  which server and which tab each widget shows, until the widget is gone.
- **What the launcher holds:** the drawn widget itself, as every launcher does
  for every widget: the tab that is open, not the others. After unpairing it is
  drawn again without any of it.

## When it reads

Only while a widget is placed, and only the servers a widget shows:

- on every push from that server, and on the silent signal (below);
- after an answer or a message was sent, when the app is opened, and on Refresh
  (which tries once more by itself, two seconds later, when it failed);
- in the app's 15 minute job, to catch what was missed. It is what finds a change
  of the chief's work or of a page after the server was started anew: until the
  phone has read once more, the server sends no signal for those two. With no widget placed the
  job reads nothing; it only makes sure that the server knows.

Never because a tab was changed.

A server allows a phone 60 requests a minute, signed answers included, so reads
keep out of their way: pushes cause one read in ten seconds at most (a phone that
was offline can get a hundred at once; the last one is always followed by a read),
all reads together at most 20 in a minute, and none before the time that a 429
gives. What a person asks for is read at once, or the widget says that it will
be in a minute.

At most one read per server is under way at a time, and an unchanged summary
costs an empty answer (`If-None-Match`). Running times count in the launcher by
themselves and cost nothing.

**The silent signal.** While a widget is placed, the app tells that server so
(the push capability `status-v1`), and the server sends a push of type `status`
when the summary changed. It has no content and it never draws a notification.
When the last widget goes, the app takes the capability back, and tries again if
the phone was offline. A server that does not serve the summary is not told: it
would drop the name without a word. It is told once it was updated.

## How it stays honest

- "Nothing needs you" appears only when the server said so at the last read, and
  that read was recent. Otherwise it says when nothing needed you. The same for
  the other tabs.
- A count that is not known is drawn as "–", never as 0. A tab has no count then.
- A state of the chief's work that this app does not know is a row like the
  others, with no state.
- It always says when it was last updated. After 35 minutes without a good read
  (counted from the phone's start too, so a clock set back changes nothing) it is dimmed, no button stands out any more, and its running times stop, with no network needed for that.
- If the last read failed it says that muster could not be reached, and since when.
  Two cells wide, and with very large text, there is room for the time only.

## What a tap does

A tap opens a screen of the app, changes the tab, or refreshes. Nothing else:
Android may run a widget's background callbacks on a locked phone, so the two
that are such callbacks change nothing but which tab is drawn and how fresh it is.

- **No buttons under words that may not read as they are**: a question, a reason
  or an answer with invisible or direction-changing characters is opened instead.
- **"Open to answer"** opens the question in muster. It is the usual way: what an
  agent said last is a chat, which the phone never gets, so a question that shows
  it has no buttons here.
- **An answer** opens the same confirmation as a notification's button
  (`StepUpActivity`): unlock, confirm with what this phone uses (a fingerprint,
  a face or the PIN), then the signed answer. First the app
  shows the whole question, the agent's whole reason if it gave one, and the
  chosen answer on a panel of its own, and going on is possible only once their
  end was on the screen. No other app can draw over that panel: Android 12 and
  later take its windows away, and on Android 11 a tap through one is refused. The system's prompt cannot be trusted with them:
  Android 12 draws its description on one line. The widget
  shows "Sending…" and then the outcome, or the next question.
- **New task** opens a small screen to type in (or to speak, with the keyboard's
  own dictation). Send asks you to confirm; the signature covers the exact
  text. It is offered only when the server says that it takes it and you have a
  chief.
  It cannot be photographed, and Back keeps what was typed.
- A phone paired read-only gets neither.

## For whoever changes it

- 🔴 **Never rename or move `MusterWidgetReceiver`.** Placed widgets are bound to
  its name, and an update that renames it kills every one of them.
- 🔴 **Never rename a `WidgetTab.key`.** It is on disk for every placed widget.
- A Glance container draws its first ten children and drops the rest without a
  word. `WidgetContentTest` counts them.
- Glance's list has one PendingIntent for all its rows, which the launcher fills
  in. That one has to be mutable, so the launcher, and nobody else, could fill in
  something other than the row's own intent and start another screen of this app
  with words of its choosing. It cannot sign an answer with it: an answer leaves
  the phone only from `StepUpActivity`, signed with a key that Android releases
  for one use after the person has confirmed on the phone's own prompt. Answer
  buttons are all the same never put in a list: each has a PendingIntent of its
  own that cannot be changed, so what is confirmed is the question that was tapped.
- The launcher picks among a few layouts (`WidgetPlan.SIZES`), but each is
  planned for the size that the launcher says the widget really has. Only the one
  that is shown carries every row: all of them go to the launcher in one piece.
- 🔴 **One drawing at a time.** Glance (1.2.0, and 1.3.0-alpha02 as well) keeps a
  layout's number only after the drawing went out. A change in between can make it
  forget, the next drawing gets the same number, and the launcher writes its words
  into the places of the one before: on Android 11 a count stood where the time
  belongs, and the time was gone. So up to Android 12 a resize is left to Glance
  alone, and `WidgetCenter.views` hands on a change only when the drawing before it
  is done. What is left: up to Android 12, two resizes while the phone's storage is
  stuck in between. The next drawing of another shape puts it right.
- Each tab has a layout of its own (the line under the open tab sees to that), so
  the launcher builds the list anew and it starts at its top.
- Words are English on every phone, so numbers, days and times are too
  (`widget_text_language`), with the phone's own choice of 12 or 24 hours. A
  translation sets its own language there.
- Names are drawn as one tidy line (`PhoneSummaryParser.tidy`). A question never
  is: what is signed is the answer to exactly what was asked.
- A server's 404 alone does not mean "too old": its config has to say so. A part
  that it leaves out of the summary does (`PhoneSummary.Area.NotServed`).
- The pictures are taken with a set clock. That the time fits at every hour is
  `WidgetContentTest`'s.
- `scripts/widget-screens` photographs every tab at every size on an emulator
  and fails when anything is cut off or does not say when it is from. CI runs it, when
  the widget or what it is built from changed (`scripts/widget-changed`), on Android 11 and 15,
  with large text and written from the right; the pictures are the
  `widget-screens-api…` artifacts of the run. **Look at them** after a change to
  the drawing. `tab-times.txt` among them says how long each tap on a tab took there.
- A launcher may put a margin of its own inside the widget. One UI 7 did on a
  Galaxy S21 after the launcher was restarted, about 10 dp on each side, until
  another tab was opened. Nothing in this app sets it or can take it away.
- What no emulator shows: another maker's launcher and its cell sizes, how taps
  behave on a locked phone, how long a push takes, and battery use.
