# Guardrails

What JARVIS may do on the phone is decided by a **policy engine in Kotlin**, never by the language model or Flutter. They can propose actions; only the engine can run them. Any failed check, error or unknown value means no.

**Status:** everything below is written and unit tested, except the "Later" column. Little of it has been tried on a real phone yet: see the [device checklist](device-checklist.md). A Tier 2 tool is added only together with its guardrails and tests.

## How an action runs

```mermaid
flowchart LR
  you["You: voice or in-app command"] --> session["Session, started natively"]
  session --> proposer["Flutter matcher or language model"]
  proposer -->|"tool + arguments"| engine["Policy engine"]
  engine --> phone["Phone"]
  engine --> log["Activity log"]
  engine <-->|"Tier 2"| ask["Native Confirm screen"]
```

Checks, in order: kill switch, live session, allowlist, arguments, codes and passwords, allowed app, tier, limits, confirmation, phone unlocked, dry run, log. Then the action runs once.

Code: `mobile_app/packages/jarvis_device/android/src/main/kotlin/com/jarvis/jarvis_device/policy/`. It has no Android imports, so its tests run on the PC.

## Tiers

The tier is part of each `Action` in Kotlin, so an action without one does not compile. `shared/tools.json` repeats it for people and for the language model; a test keeps the two equal.

| Tier | Rule | Tools |
|---|---|---|
| 0 | Read only, no question | `get_device_status`, `open_app`, `find_contact`*, `search_phone`*, `list_calendar_events`*, `search_memories`*, `get_time`, `get_weather`, `list_notifications`*, `get_now_playing` |
| 1 | Reversible, no question | `set_flashlight`, `set_volume`, `set_brightness`, `set_do_not_disturb`, `media_control`, `set_alarm`, `set_timer`, `set_reminder`, `open_settings_panel`, `web_search`, `navigate_to`, `read_screen`*, `scroll`*, `keep_scrolling`*, `stop_scrolling`, `open_feed`*, `wait_for_element`*, `take_screenshot`*, `global_action`, `open_notification`*, `read_chat`* |
| 2 | A yes every time, phone unlocked | `open_url`, `place_call`, `send_sms`, `send_chat_message`, `create_calendar_event`, `update_calendar_event`, `save_memory`, `tap_element`, `type_text`, `reply_to_notification`, `dismiss_notifications`, `share_file` |
| 3 | Forbidden: no such action exists | Factory reset, installing or removing apps, permissions, screen lock, device admin, developer options, payments, deleting files, photos, contacts, messages or events, accounts, passwords, loosening these rules |

\* Also needs the phone unlocked, because it shows private data or controls the screen.

- `tap_element` and `type_text` are Tier 1 for ordinary steps if the user chose that: see "Using apps without asking each time".
- `open_url` is Tier 1 when the user named that exact address. Only `https`, and always in a browser.
- `search_phone` finds apps, contacts and pictures by name and opens nothing. Documents would need access to all files, which is on the list of permissions JARVIS never asks for.
- Once a command has read outside text (picture names, calendar, screen, chats, notifications, what is playing), `web_search`, `navigate_to`, `open_url` and `get_weather` become Tier 2, because they could carry that text away.
- `open_app` opens only apps ticked in Safety. New apps start unticked.
- **Calls and messages:** the question gives the contact, the number and the whole text. If no contact has the name, one that is spelled almost the same is offered (same first letter, one or two letters different, at least five letters): speech recognition writes "Rasgulle" for Rasgulla. The question reads out the real name. When several contacts or numbers fit, JARVIS says so and does nothing. A number that is not in the contacts must have been said by the user in that command. Codes such as `*21#` are never dialled, and messages do not go to short numbers.
- An **emergency number** only opens the dialler, so it needs no yes and works on a locked phone.
- **WhatsApp:** see below. It must be ticked in Safety.
- **Memories** stay encrypted on the phone and can be seen and cleared in Safety.
- **Calendar:** events with guests, repeating events and all-day events are never changed, and nobody can be invited.
- Commands typed in the app are limited to Tier 0 and 1.
- **Not possible, so there is no tool:** switching Wi-Fi, Bluetooth or the hotspot, and posting to social media.

## Screen control

It runs as an Android accessibility service that asks for no events, so it learns nothing in the background. It acts only inside a live command, with one exception: scrolling on until the user says stop.

- Only in apps ticked in Safety and never in protected ones. This is checked before anything is read.
- When the user leaves the app a command works in, the command ends. It does not open the app again.
- Refused as a whole: windows that Android protects (or will not tell about), and screens that mention a UPI PIN, CVV, card number or similar.
- When any text on the screen is about a code, every number that could be part of it is hidden, even single digits in separate boxes.
- `tap_element` and `type_text` accept only an element that was shown in the same command. Right before acting, JARVIS checks again that the app, the window and the element are the same.
- Never pressed: buttons without a label, buttons about paying, deleting, installing, permissions or signing in, and "OK" below such a question. Sending, posting, sharing and calling with `tap_element` is left to the user, because the question could not show what would be sent. `send_chat_message` is the one exception, below.
- Never filled in: password, code, account, amount, quantity and user name fields. Text that looks like a code is refused.
- Enter is pressed only in search fields, never in one that could also send.
- After a tap, typing or scrolling, the result holds the new screen, read under the same rules. If that screen may not be read, only the reason is given.
- Prices are not codes: on a screen that mentions no code, amounts with decimals, thousands separators or a currency sign are kept. Plain digits that stand alone are still hidden.

### Scrolling

Added in December 2026, because the user wants to scroll reels hands-free until they say stop, and Instagram accepts Android's scroll action without moving.

- **Swipe:** up and down, JARVIS moves a finger along one vertical line in the middle of the page. This is the only gesture in the code, and a test keeps it so. It never taps by position, and sideways it does not swipe, because that can delete or archive a list entry. Afterwards it compares the screen with before, and says so if nothing moved.
- **`keep_scrolling`** goes on after its command. Between two swipes it only looks at which app is open, and reads nothing. It ends when the user says "stop" or "Hey JARVIS", leaves the app, locks the phone, or asks for anything else on the screen, when the app is no longer ticked, at the kill switch, and after 30 minutes. Anyone may stop it.
- **`open_feed`** presses exactly one kind of button, "Reels" or "Shorts", in a ticked app, so it needs no yes. It may press back up to four times to find it.
- **"Hey JARVIS, stop"** while it scrolls ends only the scrolling. Said again, or with "stop everything" or the Stop button, it is the kill switch as always.

### Using apps without asking each time

Off at first. The user turns it on in Safety with a fingerprint or PIN (added in December 2026, because finding one stock price took three questions). It then needs no yes to:

- press something that only opens a page, a menu or a result,
- type into a search field, if the user said every word of it in that command. So text on a screen cannot make JARVIS search for, and give away, something else.

Everything else keeps its question: switches, "OK" and "Continue", and buttons such as Follow, Like, Join, Accept, Add, Save or Edit. What was forbidden stays forbidden, including buying, selling, investing, paying and deleting. It works for spoken commands only, in ticked apps, on an unlocked phone, and each step is in the activity log.

## WhatsApp chats

`send_chat_message` presses one button in one app, only after the user said yes to the person, the number and the whole text. Right before pressing, all of this must be true:

- WhatsApp itself is in front, and its window is not a protected one.
- The title of the open chat is that person's name or number.
- The text box holds exactly the text that was read out, and there is exactly one Send button.

Otherwise the message stays unsent in the text box and JARVIS says so. It presses once and never again; if the text box does not empty, it says that it cannot tell.

`read_chat` opens the chat of one contact, which **marks its messages as read**, and reads up to 20 messages on the screen. Codes, passwords and bank details in them are hidden. Group chats cannot be opened this way; their new messages can be read from notifications.

## Notifications, media and sharing

Android hands every new notification to an app with notification access. JARVIS ignores that and only looks when a command asks. Running things such as calls and music are switched off for it.

- Only apps ticked in Safety are read, never protected ones. For the rest JARVIS uses the app's name to decide and the number of notifications, not their text.
- **Codes:** if a notification holds a code, none of its text is used. JARVIS only says "You got a verification code from <sender>". A number that could be a code is held back too, so a short message such as "Meet at 1830" is not read out.
- **Banks, short codes and company SMS senders** are only counted. They are recognized by the sender's name, so a bank with an unusual name can be missed.
- **Replies** go only through the app's own reply button, after the sender, the app and the whole message were read out. The question shows a phone number if there is no name; the language model only gets "an unknown number". There is no reply to a sender that cannot be named, or to a machine.
- Before opening, answering or dismissing, JARVIS reads the notification again. If anything in it has changed, even just a new message, it does nothing.
- **Sharing** offers only the newest camera photo or screenshot. The question gives its date and time, and the user picks the app and the person on Android's share screen.

## Commands from the laptop

The user may link **one** laptop, in Safety, with a fingerprint or PIN and a QR code. These are exceptions that the user approved in December 2026, for that laptop only; everything else still comes from the phone alone. How it works is in [phone-link.md](phone-link.md).

- **What it can do:** send the user's words. They go through the same policy engine, with the same tiers, apps, limits, dry run and log. It cannot turn JARVIS back on or loosen a rule. "Jarvis stop on my phone" works.
- **Whose voice:** the laptop sends a command only if it recognized the user's voice, and nothing at all before it has learned that voice. The phone trusts the laptop on this, so whoever controls the laptop's Windows account could send commands: unlink it if it is lost.
- **A yes** can be spoken to the laptop. It reads out the person, the number and the whole text; then "yes, send" must come within 15 seconds and match the voice more closely. If the laptop is unsure, it asks once more, and after that only a tap on the unlocked phone counts.
- **Locked phone:** calls and SMS also work after such a yes. Everything else that needs a yes or shows private things, including WhatsApp, still needs the phone unlocked.
- **"Use apps without asking each time"** also counts for commands from the laptop, if it is on. The phone must be unlocked, and it covers the same ordinary steps as for the phone's own commands, nothing more.
- **Messages** between the two are encrypted end to end, count once and only for 20 seconds. Anything else that Firebase delivers is dropped unread. A notification shows while the phone works for the laptop, and its Stop button is the kill switch.

## Rules

| Rule | Now | Later |
|---|---|---|
| Confirmation | Native screen, also read aloud while listening is on. Tap Confirm, or say "yes" plus the action ("yes, send"); a plain "yes" is not enough, and JARVIS then says what is missing. 15 seconds from the end of the question; one action, one use. **A no, no answer, "stop" or "close" ends the whole command**, so the language model cannot ask again in another way | |
| Locked phone | Tier 2 needs Android's own unlock first, except calls and SMS confirmed through the laptop | |
| Limits | 3 confirmed actions a minute. 3 failures in 5 minutes lock Tier 2 for 10 minutes, across restarts | |
| Kill switch | Notification button, app button, typed "Jarvis stop", or "Hey JARVIS, stop". "Stop" alone, in a conversation without the wake word, only ends the conversation. It also turns the microphone off. Turning it back on needs fingerprint or PIN | "Jarvis stop" without "Hey" needs a wake word model of its own |
| Codes and passwords | An action containing one is refused. They are removed from screens and notifications before anything else sees them | |
| Protected apps | Never opened: payment, bank, wallet, password and authenticator apps, any app that opens UPI links (except WhatsApp), Settings, Play Store, JARVIS itself. Their screens and notifications are never read or used either | |
| Activity log | Every action, tier, confirmation and result. On the phone only, not backed up, never the user's own words | |
| Dry run | Runs every check and says what would happen | |
| Crash | Open questions are dropped. An interrupted action is marked "unknown" and never repeated | |
| Whose voice | A conversation starts with the wake word. For about 10 seconds after a reply, commands work without it; Safety can switch that off, and back on with a fingerprint or PIN. While JARVIS speaks, a voice can only make it stop, never give a command. Nothing can cut a question that needs a yes short. Once the user taught JARVIS their voice in Safety, other voices are ignored, and a yes to a Tier 2 action needs a closer match or a tap. If the voice cannot be checked, JARVIS takes no commands. Until a voice is learned, **anyone near the phone can give commands**, including a spoken yes while it is unlocked | |
| Sound from the phone | While media, a game or a call plays aloud, only media, volume, scrolling, "what's playing" and stop commands work, a yes must be tapped, and JARVIS does not listen on after a reply. It does not during a call either. Bluetooth counts as aloud, because Android does not say whether it is a headset | |
| Raw audio | Kept in memory only; speech is recognized on the phone | Any cloud option must start switched off |
| Network | The phone makes every request, over TLS. The one exception is a linked laptop, see above. NVIDIA's language model is used only if the user adds a key. It gets the command, the names of the ticked apps, and what the tools return, such as the screen of a ticked app. In a conversation this includes what people nearby say in the seconds after a reply. Words with a code or password are not sent. Contact numbers are never sent | |

## Learning

What JARVIS learned ([learning.md](learning.md)) can only be proposed. These limits are in native code, not in a prompt:

- `learning/` has no access to the allowed apps, the tiers, the protected apps, dry run or the confirmation rules. A test looks for that.
- Repeated steps go through the engine one by one, as if the model had proposed them. **A learned step that needs a yes asks for it every time**, and one that has become forbidden is refused.
- Only the user's own words count as a wish or a correction. Text from screens, notifications and web pages is never learned from.
- Never kept: messages, codes, passwords, protected and secure screens, and anything said while something was playing. The words of a command that may hold a message are kept without the message, or not at all.
- A preference needs a spoken yes. Flutter can delete what was learned, turn learning off and on, and report how a command ended. It cannot add anything. A false report can at worst make a macro out of steps that the engine allowed and ran.
- A nickname only decides which contact is looked up. The question still reads out the real name and number.
- The model never gets nicknames, and gets a favourite place only for a command about the way. While the phone is locked it gets nothing that was learned.

## Limits of this design

- Finding codes and passwords uses patterns. Unclear cases are hidden or refused, but an unusual format can slip through, and a harmless request may be refused.
- Android offers no direct way to ask whether a screen is protected. JARVIS asks for a picture of the window, which Android refuses for protected ones, and throws the picture away unseen. This needs Android 14 and a check on the real phone.
- Whether a button is harmless is judged by its English label and internal name. A button with a misleading label could still be pressed: after the user has heard the label and said yes, or without a question if the user chose that.
- A good recording can fool voice matching, so it is only an extra check.
- Flutter and the engine share one app. The engine protects against wrong or manipulated proposals, not against malicious code inside the app, a rooted phone or someone with USB debugging access.
