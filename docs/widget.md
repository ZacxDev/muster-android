# The home screen widget

One widget. It answers a bigger question each time it is made bigger.

| Size | What it shows |
|---|---|
| 2×1 | How many things need you |
| 2×2 | Who is asking, what, and how long it has waited |
| 4×1 | How many need you, are working, have finished; each number opens its list |
| 4×2 | The most urgent question, with its answers as buttons; with none waiting, who is working and who finished last |
| 4×3 | Also every other question, every agent, your chief, New task, Refresh |
| 4×4 and taller | Also why the agent asks, and the next question in its own words |
| Wide (tablet, unfolded) | The same in two columns: what needs you and what is done, and what goes on |

**Every size, in every state, says when it was last updated, with the weekday**
(a widget whose app was stopped is never drawn again to add it), and with several
servers whose it is. When space is short, or the phone's text is large, other
things go first. Answer buttons are drawn only under a question that is there to
read in full, and only all of its options together. One button stands out at most.

## What it can read and show

The phone's device credential may read one short summary from each server
(`GET /api/device/state`): the counts, the first line of each open question and
the reason the agent gave for it (up to 280 characters), the names of your agents and whether each is working, quiet or finished, and how
many new messages your chief has. **Never a chat, and it can change nothing.**

- **Numbers only.** On the server's own page (Account → Devices) you can set a
  phone to numbers only. The server then sends no names and no questions. The
  app has no switch for it, only a link to that page (Phone settings → What this
  phone may read), so that whoever holds the phone's credential cannot turn the
  names back on.
- **Anyone who can see your home screen can read it.** Android has no way for a
  widget to hide its text. It is therefore declared for the home screen only,
  and from Android 16 as `not_keyguard`, which keeps it off the lock screen.
- **What is kept on the phone:** the last summary of each server that a widget
  shows, and when it was read, encrypted with the same Keystore key as the
  pairing, in storage that is never backed up. It is deleted when the phone is
  unpaired, when muster ends the pairing, when the server is removed and when no
  widget shows that server any more. Unpairing deletes it before the server is
  even asked. A summary read under one pairing is never
  shown under another.
- **What the launcher holds:** the drawn widget itself, as every launcher does
  for every widget. After unpairing it is drawn again without any of it.

## When it reads

Only while a widget is placed, and only the servers a widget shows:

- on every push from that server, and on the silent signal (below);
- after an answer or a message was sent, when the app is opened, and on Refresh;
- in the app's 15 minute job, to catch what was missed. With no widget placed the
  job reads nothing; it only makes sure that the server knows.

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
  that read was recent. Otherwise it says when nothing needed you.
- A count that is not known is drawn as "–", never as 0.
- It always says when it was last updated. After 35 minutes without a good read
  (counted from the phone's start too, so a clock set back changes nothing) it is dimmed, no button stands out any more, and its running times stop, with no network needed for that.
- If the last read failed it says that muster could not be reached, and since when.
  Two cells wide, and with very large text, there is room for the time only.

## What a tap does

A tap opens a screen of the app, or refreshes. Nothing else: Android may run a
widget's background callbacks on a locked phone, so none of them changes
anything.

- **No buttons under words that may not read as they are**: a question, a reason
  or an answer with invisible or direction-changing characters is opened instead.
- **"Open to answer"** opens the question in muster. It is the usual way: what an
  agent said last is a chat, which the phone never gets, so a question that shows
  it has no buttons here.
- **An answer** opens the same confirmation as a notification's button
  (`StepUpActivity`): unlock, fingerprint, then the signed answer. First the app
  shows the whole question, the agent's whole reason if it gave one, and the
  chosen answer on a panel of its own, and going on is possible only once their
  end was on the screen. No other app can draw over that panel: Android 12 and
  later take its windows away, and on Android 11 a tap through one is refused. The system's prompt cannot be trusted with them:
  Android 12 draws its description on one line. The widget
  shows "Sending…" and then the outcome, or the next question.
- **New task** opens a small screen to type in (or to speak, with the keyboard's
  own dictation). Send asks for the fingerprint; the signature covers the exact
  text. It is offered only when the server says that it takes it and you have a
  chief.
  It cannot be photographed, and Back keeps what was typed.
- A phone paired read-only gets neither.

## For whoever changes it

- 🔴 **Never rename or move `MusterWidgetReceiver`.** Placed widgets are bound to
  its name, and an update that renames it kills every one of them.
- A Glance container draws its first ten children and drops the rest without a
  word. `WidgetContentTest` counts them.
- Glance's list has one PendingIntent for all its rows, which the launcher fills
  in. Answer buttons are therefore never put in a list: each has a PendingIntent
  of its own that cannot be changed.
- The launcher picks among a few layouts (`WidgetPlan.SIZES`), but each is
  planned for the size that the launcher says the widget really has.
- Words are English on every phone, so numbers and times are too
  (`widget_text_language`). A translation sets its own language there.
- A server's 404 alone does not mean "too old": its config has to say so.
- `scripts/widget-screens` photographs every size in every state on an emulator
  and fails when anything is cut off or does not say when it is from. CI runs it, when
  the widget or what it is built from changed (`scripts/widget-changed`), on Android 11 and 15, light and
  dark, with large text and written from the right; the pictures are the
  `widget-screens-api…` artifacts of the run. **Look at them** after a change to
  the drawing.
- What no emulator shows: another maker's launcher and its cell sizes, how taps
  behave on a locked phone, how long a push takes, and battery use.
