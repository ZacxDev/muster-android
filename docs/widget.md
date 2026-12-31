# The home screen widget

One widget. It answers a bigger question each time it is made bigger.

| Size | What it shows |
|---|---|
| 2×1 | How many things need you |
| 2×2 | Who is asking, and what |
| 4×1 | How many need you, are working, have finished; each number opens its list |
| 4×2 | The most urgent question, with its answers as buttons |
| 4×3 and taller | Also every other question, every agent, your chief, New task, Refresh |
| Wide (tablet, unfolded) | The same in two columns |

When space is short, or the phone's text is large, the less important things go
first. Answer buttons are drawn only under a question that is there to read in
full, and only all of its options together.

## What it can read and show

The phone's device credential may read one short summary from each server
(`GET /api/device/state`): the counts, the first line of each open question, the
names of your agents and whether each is working, quiet or finished, and how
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
  widget shows that server any more. A summary read under one pairing is never
  shown under another.
- **What the launcher holds:** the drawn widget itself, as every launcher does
  for every widget. After unpairing it is drawn again without any of it.

## When it reads

Only while a widget is placed, and only the servers a widget shows:

- on every push from that server, and on the silent signal (below);
- after an answer or a message was sent, when the app is opened, and on Refresh;
- in the app's 15 minute job, to catch what was missed.

At most one read per server is under way at a time, and an unchanged summary
costs an empty answer (`If-None-Match`). Running times count in the launcher by
themselves and cost nothing.

**The silent signal.** While a widget is placed, the app tells that server so
(the push capability `status-v1`), and the server sends a push of type `status`
when the summary changed. It has no content and it never draws a notification.
When the last widget goes, the app takes the capability back.

## How it stays honest

- "Nothing needs you" appears only when the server said so at the last read, and
  that read was recent. Otherwise it says when nothing needed you.
- A count that is not known is drawn as "–", never as 0.
- It always says when it was last updated. After 35 minutes without a good read
  it is dimmed, no button stands out any more, and its running times stop, with no network needed for that.
- If the last read failed it says that muster could not be reached, and since when.
  Two cells wide, and with very large text, there is room for the time only.

## What a tap does

A tap opens a screen of the app, or refreshes. Nothing else: Android may run a
widget's background callbacks on a locked phone, so none of them changes
anything.

- **An answer** opens the same confirmation as a notification's button
  (`StepUpActivity`): unlock, fingerprint, then the signed answer. The widget
  shows "Sending…" and then the outcome, or the next question.
- **New task** opens a small screen to type in (or to speak, with the keyboard's
  own dictation). Send asks for the fingerprint; the signature covers the exact
  text. It is offered only when the server says that it takes it and you have a
  chief.
- A phone paired read-only gets neither.

## For whoever changes it

- 🔴 **Never rename or move `MusterWidgetReceiver`.** Placed widgets are bound to
  its name, and an update that renames it kills every one of them.
- A Glance container draws its first ten children and drops the rest without a
  word. `WidgetContentTest` counts them.
- Glance's list has one PendingIntent for all its rows, which the launcher fills
  in. Answer buttons are therefore never put in a list: each has a PendingIntent
  of its own that cannot be changed.
- `scripts/widget-screens` photographs every size in every state on an emulator
  and fails when anything is cut off. CI runs it on Android 11 and 15, light and
  dark, with large text and written from the right; the pictures are the
  `widget-screens-api…` artifacts of the run. **Look at them** after a change to
  the drawing.
- What no emulator shows: another maker's launcher and its cell sizes, how taps
  behave on a locked phone, how long a push takes, and battery use.
