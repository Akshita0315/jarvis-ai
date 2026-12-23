# JARVIS phone control: architecture

Control an Android phone by voice. The phone app works on its own: it needs no PC and no server. Set phrases run with no network. If the user adds an NVIDIA key, commands in other words go straight from the phone to a language model there, which proposes tools that the phone runs. It can also work through the screens of the apps the user ticked.

**Status:** all milestones, (a) to (f), and the policy engine are written and unit tested. Milestone (a) has been installed and opened on a phone; nothing has been through the device checklist yet. Voice matching is built for the laptop and the phone. The laptop can send commands to the phone once they are linked: see [phone-link.md](phone-link.md). What JARVIS may do, and how that is enforced, is in [guardrails.md](guardrails.md).

## Overview

```mermaid
flowchart TB
  subgraph phone[Android phone]
    mic["Mic service, wake word (c)"] --> stt["Speech to text (c)"]
    stt --> router["Fast-path router, Dart (b)"]
    router -->|match| engine["Policy engine, Kotlin"]
    router -->|"no match, if there is a key"| client["Language model client, Dart (d)"]
    client -->|proposed tool calls| engine
    engine -->|results| client
    engine --> controls["Phone controls, Kotlin (a)"]
    engine --> tts["Text to speech (c)"]
  end
  subgraph pc[PC, separate]
    win["Windows voice client"]
    api["Chat backend"]
  end
  model["NVIDIA API"]
  client <-->|"TLS + the user's own key"| model
  win -->|/chat| api
  catalog["shared/tools.json"] -.-> router
  catalog -.-> client
  catalog -.-> win
```

## Components

| Component | Where | Notes |
|---|---|---|
| Tool catalog | `shared/tools.json` | One entry per capability: input schema, platforms, tier. It describes tools; it does not permit them |
| Policy engine | `mobile_app/packages/jarvis_device/.../policy/` | The only way anything runs. Validates arguments, enforces tiers and confirmation, keeps the log |
| Native plugin | `mobile_app/packages/jarvis_device/` | Phone controls, the Confirm and Safety screens, reminders. Interface defined with Pigeon |
| Phrase grammar (b) | `shared/grammar.json` | Phrases mapped to tools. The Dart and Python matchers pass the same cases in `grammar_cases.json` |
| Phone API | `backend/phone/` | **No longer used by the app.** The earlier server on the PC between phone and Claude |
| Smart path (d) | `mobile_app/lib/smart/` | Optional. Sends the words to NVIDIA's API, puts each proposed tool call to the engine, returns the results |
| WhatsApp (f) | `policy/ChatActions.kt`, `policy/ChatControl.kt` | Sends and reads in one chat through WhatsApp's own screen |
| Learning | `packages/jarvis_device/.../learning/`, `backend/learning.py` | Repeats what worked, learns from corrections. See [learning.md](learning.md) |

### Decisions

- **Wake word: openWakeWord.** Picovoice ended Porcupine's free tier on 30 June 2026 and has no personal plan. The "hey jarvis" model is the one the Windows client uses. It is licensed CC BY-NC-SA 4.0, so non-commercial use only. `WakeWord.kt` runs the same ONNX models with ONNX Runtime, and a test compares its scores with the Python version's.
- **Speech to text: Android's on-device recognizer**, in Indian English, then US English if the phone lacks it. English only, by the user's choice (December 2026). It needs Android 12, hence `minSdk` 31. There is no cloud fallback yet; if one is added it must be off until the user turns it on. sherpa-onnx is the alternative behind the same interface (`Ears`).
- **No PC (December 2026, the user's choice).** The phone used to need a server on the PC for anything beyond set phrases. Now messages, memories and weather work with set phrases, and the language model is called directly over plain HTTPS (`nvidia.dart`).
- **NVIDIA instead of Claude (December 2026, the user's choice).** The model is `nvidia/nemotron-3.5-lightning-30b-a3b`, the one in the PC's `.env`. The user types the key in the app. NVIDIA's list of models accepts any key, so a key is checked with a tiny real request. Gemma E2B on the phone was considered: with about 1 GB of free memory it would be too slow and unreliable for working through screens.
- **Reasoning stays on.** In tests with made-up screens, the model without it invented share prices; with it, all lookups were right. Instructions alone did not prevent this, so the code helps: `web_search` and `open_url` are left out when the user names an app, and an answer with a number of three or more digits that no tool returned is sent back once, then replaced by "I will not guess".
- **Thinking is limited, and left out where a check is possible.** Measured with made-up screens: a step takes the model 3 to 4 seconds with reasoning, and up to 17 when it goes on for long; about 1 second without. `reasoning_budget` ends the long ones. The first step is tried without reasoning for two kinds of commands only: a search in the app that the user named, which is used only if the app and the words are the user's, and a question of general knowledge that needs no tool. Anything else is thought about as before, and so is every answer read from a screen.
- **A single result is opened without asking the model**, when the user wants a price. With several, the model decides. A price in an app now takes two requests instead of three: about 4 seconds of waiting for the model instead of 10.
- **The phone checks every tool call** against the catalog's schema, because the model does not guarantee it.
- **One conversation per command.** The last 20 commands of the past 12 hours that went to the language model are kept in the app's memory as plain text, also those that did not work out, so that "try again" does. They are left out while the phone is locked, never saved, and gone when the app stops.
- **"Him" stays on the phone.** Who the last message or call was with, and its text, are kept in `tool_executor.dart`. The model is only told that it may write "him" or "the same message"; the name and text are filled in on the phone, and the question before sending reads out the real ones. Messages sent with set phrases still never reach the model.
- **Screens settle before they are read.** Apps load in steps, so JARVIS waits until the layout stops changing, but not for text: prices never stand still.
- **Names, not numbers.** The language model gets contact names and an id that works only during that command. The phone turns the id into a number, and a number that the user did not say is refused.
- **WhatsApp through its screen.** WhatsApp lets no app send or read. JARVIS opens the chat by phone number and finds the title, text box, Send button and messages by WhatsApp's internal names. A WhatsApp update can rename them; then JARVIS leaves Send to the user instead of guessing. New messages are read from notifications first, because opening a chat marks it as read.
- **Questions for missing parts.** "Send a message to mom" is answered with "What should I say to mom?". The answer only completes the proposal; the usual confirmation still follows.
- **Learning stays on each device.** The phone keeps its own file instead of using the laptop's MongoDB, because it must work without the PC. Macros are matched against the words before the model is asked, after the set phrases.
- **Weather** comes from Open-Meteo, which gets the name of the place, and only after the engine allowed the call.
- **The PC's `/chat` route** also uses NVIDIA, but has nothing to do with the phone.
- **Dart keeps running in the background** through a Flutter engine owned by the microphone service (`voiceMain` in `lib/main.dart`), so routing logic is not written twice. Hearing, speaking and confirming are native, because Dart is not trusted with them.
- **Conversations (December 2026, the user's choice).** After a reply JARVIS listens on without the wake word. Two silent tries, about 10 seconds, end the conversation; so do failed commands and talk not meant for JARVIS, so that a television cannot keep it going. The language model is told that such words may be for someone else, and then stays silent.
- **Interrupting only makes JARVIS stop and listen.** While it speaks, the microphone looks for the wake word and for a voice clearly louder than what is left of JARVIS's own (`Interruption.kt`), with Android's echo removal. Words are recognized only once it is quiet, so nothing it reads out can become a command. The price: words said over JARVIS are lost. Its level check needs two seconds of JARVIS's voice to learn, counted over all sentences since the start or the last change of volume, and depends on the phone's echo removal; "Hey JARVIS" works sooner and anywhere, also while a command is running. A question for a missing detail can be answered before its end. One that needs a yes cannot be cut short.

- **The fast path only acts when it is sure.** Two requests in one sentence, an unclear time or an out-of-range number do not match, and go to the smart path instead. A bare "7" means the next 7 o'clock; the reply always says which time was set.

## Voice flow

`ListeningService` (foreground service, microphone type) owns one `VoiceLoop`, which moves between these steps:

1. **Wait** for "Hey JARVIS" with `WakeWord`. Sound stays in memory.
2. **Listen** for one sentence. The microphone is handed to Android's recognizer; a beep says when to speak.
3. **Run**: start a voice session, let Dart match the words, and wait for the reply.
4. **Ask**, only for Tier 2: read the action out, then listen for "yes, <action>".
5. **Speak** the reply, ready to be interrupted.
6. **Listen on** for the next command. After about 10 seconds of silence, or "stop", go back to waiting.

## Data flow

**Fast path:** transcript, grammar match, tool name and arguments, policy engine, phone, spoken result.

**Learned path:** no phrase matched, but a macro does. The native side proposes its steps to the policy engine one by one. The model is only asked to word an answer from the last screen.

**Smart path (d):**
1. The phone sends the transcript and the names of the tools this command may use. The engine provides both, and holds back words that contain a code or password.
2. The app calls the language model with those tools' schemas, and checks each tool call against the schema.
3. Each tool call goes to the policy engine, which refuses it or runs it, asking the user first if needed, and returns the result.
4. This repeats until the model answers, for at most 25 steps. JARVIS says "One moment" if it takes more than two.

A tool call is run only from a complete reply. A request that failed is tried again, because nothing of it was run.

## Latency budget

Targets, not measurements. Each is measured on the real phone in the milestone shown.

| Stage | Target | Measured in |
|---|---|---|
| Wake word detected | < 300 ms | c |
| Silence that ends a command | 500-700 ms | c |
| Final transcript | 100-400 ms | c |
| Fast path: transcript to action | < 300 ms | b |
| Smart path: transcript to first action | 1.5-4 s | d |
| Finding one fact in an app, about six steps | 10-20 s | e |

From the end of speech, a fast-path command should feel like about one second. Exact matches on partial transcripts can shorten that.

## Battery

Estimate: 1-2% per hour for always-on listening. Most of it is keeping the processor awake, not the model: openWakeWord's authors report 15-20 models in real time on one Raspberry Pi 3 core. To be replaced by an 8-hour test on the real phone (see the device checklist).

## Safety

See [guardrails.md](guardrails.md). In addition:

- Raw audio is never logged or stored.
- Commands are not saved anywhere. Memories and the NVIDIA key are encrypted on the phone with a key that cannot leave it.
- The routes in `backend/main.py` have no token, so **never** expose port 8000.

## Android limits

- **After a reboot** Android 14+ will not let an app start microphone listening from the background. The user taps a notification once. The same goes for a crash.
- **Accessibility:** Google Play restricts AccessibilityService use, and Android 17's Advanced Protection mode blocks it for apps that are not accessibility tools. This app is for personal sideloading.
- **Notifications:** Android 15+ removes one-time codes from what apps like this one can see. JARVIS does not ask for the permission that would undo that.
- **Wi-Fi and Bluetooth** cannot be switched directly by apps, so JARVIS opens the panel.
- **Do Not Disturb:** on Android 15+ an app can only switch its own Do Not Disturb rule, so "off" does not end a mode the user turned on themselves.
- **Alarms** go to the clock app, which rings at the next matching time. "9 pm tomorrow" said in the morning is therefore not accepted offline.
- It cannot unlock the phone, and apps such as banking may hide their screens.

## Milestones

| | Scope |
|---|---|
| a | Flutter app, native plugin, tool catalog, executor |
| b | Fast-path commands, shared grammar, Windows assistant on the same matcher |
| c | Wake word, speech to text, spoken replies |
| d | Tool calling with a language model, calls, SMS, calendar, basic spoken confirmation |
| e | Screen control through AccessibilityService |
| f | Notifications, what is playing, sharing the newest photo or screenshot. Then: no PC, sending and reading in WhatsApp, memories on the phone |
