# Guardrails

What JARVIS may do on the phone is decided by a **policy engine in Kotlin**, never by the language model, the backend or Flutter. They can propose actions; only the engine can run them. Any failed check, error or unknown value means no.

**Status:** the engine and everything marked "now" below is written and unit tested. The rest arrives with the milestone shown. A Tier 2 tool is added only together with its guardrails and tests.

## How an action runs

```mermaid
flowchart LR
  you["You: voice or in-app command"] --> session["Session, started natively"]
  session --> proposer["Flutter matcher or Claude"]
  proposer -->|"tool + arguments"| engine["Policy engine"]
  engine --> phone["Phone"]
  engine --> log["Activity log"]
  engine <-->|"Tier 2"| ask["Native Confirm screen"]
```

Checks, in order: kill switch, live session, allowlist, arguments, codes and passwords, allowed app, tier, limits, confirmation, phone unlocked, dry run, log. Then the action runs once.

Code: `mobile_app/packages/jarvis_device/android/src/main/kotlin/com/jarvis/jarvis_device/policy/`. It has no Android imports, so its tests run on the PC.

## Tiers

The tier is part of each `Action` in Kotlin, so an action without one does not compile. `shared/tools.json` repeats it for people and for Claude; a test keeps the two equal.

| Tier | Rule | Tools |
|---|---|---|
| 0 | Read only, no question | `get_device_status`, `open_app`, `find_contact`*, `list_calendar_events`*, `search_memories`*, `get_time`, `get_weather` (now); `list_notifications`*, `get_now_playing` (f) |
| 1 | Reversible, no question | `set_flashlight`, `set_volume`, `set_brightness`, `set_do_not_disturb`, `media_control`, `set_alarm`, `set_timer`, `set_reminder`, `open_settings_panel`, `web_search`, `navigate_to`, `read_screen`*, `scroll`*, `wait_for_element`*, `take_screenshot`*, `global_action` (now); `open_notification`* (f) |
| 2 | A yes every time, phone unlocked | `open_url`, `place_call`, `send_sms`, `send_chat_message`, `create_calendar_event`, `update_calendar_event`, `save_memory`, `tap_element`, `type_text` (now); `reply_to_notification`, `dismiss_notifications`, `share_file` (f) |
| 3 | Forbidden: no such action exists | Factory reset, installing or removing apps, permissions, screen lock, device admin, developer options, payments, deleting files, photos, contacts, messages or events, accounts, passwords, loosening these rules |

\* Also needs the phone unlocked, because it shows private data or controls the screen.

- `open_url` is Tier 1 when the user named that exact address. Only `https`, and always in a browser.
- Once a command has read outside text (calendar, screen, notification), `web_search`, `navigate_to`, `open_url` and `get_weather` become Tier 2, because they could carry that text away.
- `open_app` opens only apps ticked in Safety. New apps start unticked.
- **Calls and messages:** the question gives the contact, the number and the whole text. When several contacts or numbers fit, JARVIS says so and does nothing. A number that is not in the contacts must have been said by the user in that command. Codes such as `*21#` are never dialled, and messages do not go to short numbers.
- An **emergency number** only opens the dialler, so it needs no yes and works on a locked phone.
- **WhatsApp** offers no way to send, so JARVIS writes the message there and the user presses Send. WhatsApp must be ticked in Safety.
- **Calendar:** events with guests, repeating events and all-day events are never changed, and nobody can be invited.
- Commands typed in the app are limited to Tier 0 and 1.
- **Not possible, so there is no tool:** switching Wi-Fi, Bluetooth or the hotspot, and posting to social media.

## Screen control

It runs as an Android accessibility service that asks for no events, so it learns nothing in the background. It acts only inside a live command.

- Only in apps ticked in Safety and never in protected ones. This is checked before anything is read.
- Refused as a whole: windows that Android protects (or will not tell about), and screens that mention a UPI PIN, CVV, card number or similar.
- When any text on the screen is about a code, every number that could be part of it is hidden, even single digits in separate boxes.
- `tap_element` and `type_text` accept only an element that was shown in the same command. Right before acting, JARVIS checks again that the app, the window and the element are the same.
- Never pressed: buttons without a label, buttons about paying, deleting, installing, permissions or signing in, and "OK" below such a question. Sending, posting, sharing and calling from the screen is left to the user, because the question could not show what would be sent.
- Never filled in: password, code, account, amount and user name fields. Text that looks like a code is refused.

## Rules

| Rule | Now | Later |
|---|---|---|
| Confirmation | Native screen, also read aloud while listening is on. Tap Confirm, or say "yes" plus the action ("yes, send"); a plain "yes" is not enough. 15 seconds from the end of the question; one action, one use | |
| Locked phone | Tier 2 needs Android's own unlock first | |
| Limits | 3 confirmed actions a minute. 3 failures in 5 minutes lock Tier 2 for 10 minutes, across restarts | |
| Kill switch | Notification button, app button, typed "Jarvis stop", or "Hey JARVIS, stop". It also turns the microphone off. Turning it back on needs fingerprint or PIN | "Jarvis stop" without "Hey" needs a wake word model of its own |
| Codes and passwords | An action containing one is refused. They are hidden from screen text before anything else sees it | (f) the same for notifications |
| Protected apps | Never opened: payment, bank, wallet, password and authenticator apps, any app that opens UPI links (except WhatsApp), Settings, Play Store, JARVIS itself. Never read, pressed, filled in or scrolled either | (f) notifications never read |
| Activity log | Every action, tier, confirmation and result. On the phone only, not backed up, never the user's own words | |
| Dry run | Runs every check and says what would happen | |
| Crash | Open questions are dropped. An interrupted action is marked "unknown" and never repeated | |
| Whose voice | Every command needs the wake word, and the microphone is off while JARVIS speaks | Optional voice matching. Until then, **anyone near the phone can give commands**, including a spoken yes while it is unlocked |
| Sound from the phone | While media, a game or a call plays aloud, only media, volume and stop commands work, and a yes must be tapped. Bluetooth counts as aloud, because Android does not say whether it is a headset | |
| Raw audio | Kept in memory only; speech is recognized on the phone | Any cloud option must start switched off |
| Backend | The phone makes every request, over TLS with a token that changes; the backend cannot push. Words with a code or password are not sent. Contact numbers are never sent | |

## Limits of this design

- Finding codes and passwords uses patterns. Unclear cases are hidden or refused, but an unusual format can slip through, and a harmless request may be refused.
- Android offers no direct way to ask whether a screen is protected. JARVIS asks for a picture of the window, which Android refuses for protected ones, and throws the picture away unseen. This needs Android 14 and a check on the real phone.
- Whether a button is harmless is judged by its English label and internal name. A button with a misleading label could still be pressed, but only after the user has heard the label and said yes.
- A good recording can fool voice matching, so it is only an extra check.
- Flutter and the engine share one app. The engine protects against wrong or manipulated proposals, not against malicious code inside the app, a rooted phone or someone with USB debugging access.
