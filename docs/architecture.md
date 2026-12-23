# JARVIS phone control: architecture

Control an Android phone by voice. Common commands run on the phone with no network; everything else goes to the FastAPI backend, where Claude picks tools and the phone runs them.

**Status:** all milestones, (a) to (f), and the policy engine are written and unit tested. Milestone (a) has been installed and opened on a phone; nothing has been through the device checklist yet. Optional voice matching is not built. What JARVIS may do, and how that is enforced, is in [guardrails.md](guardrails.md).

## Overview

```mermaid
flowchart TB
  subgraph phone[Android phone]
    mic["Mic service, wake word (c)"] --> stt["Speech to text (c)"]
    stt --> router["Fast-path router, Dart (b)"]
    router -->|match| engine["Policy engine, Kotlin"]
    router -->|no match| client["Backend client (d)"]
    client -->|proposed tool calls| engine
    engine -->|results| client
    engine --> controls["Phone controls, Kotlin (a)"]
    engine --> tts["Text to speech (c)"]
  end
  subgraph pc[PC]
    api["FastAPI assistant endpoint (d)"]
    claude["Claude API"]
    db[("MongoDB")]
    win["Windows voice client"]
  end
  client <-->|"requests made by the phone: TLS + device token, over Tailscale"| api
  api <--> claude
  api <--> db
  win -->|existing /chat| api
  catalog["shared/tools.json"] -.-> router
  catalog -.-> api
  catalog -.-> win
```

## Components

| Component | Where | Notes |
|---|---|---|
| Tool catalog | `shared/tools.json` | One entry per capability: input schema, platforms, tier. It describes tools; it does not permit them |
| Policy engine | `mobile_app/packages/jarvis_device/.../policy/` | The only way anything runs. Validates arguments, enforces tiers and confirmation, keeps the log |
| Native plugin | `mobile_app/packages/jarvis_device/` | Phone controls, the Confirm and Safety screens, reminders. Interface defined with Pigeon |
| Phrase grammar (b) | `shared/grammar.json` | Phrases mapped to tools. The Dart and Python matchers pass the same cases in `grammar_cases.json` |
| Phone API (d) | `backend/phone/` | An app of its own, separate from `backend/main.py`, so that only routes with a token can be reached from outside the PC. Requests are made by the phone, with streamed replies, so the backend cannot start anything. Runs the Claude tool loop; the phone decides on each call |
| Smart path (d) | `mobile_app/lib/smart/` | The phone's side of it: sends the words, puts each proposed tool call to the engine, returns the results |

### Decisions

- **Wake word: openWakeWord.** Picovoice ended Porcupine's free tier on 30 June 2026 and has no personal plan. The "hey jarvis" model is the one the Windows client uses. It is licensed CC BY-NC-SA 4.0, so non-commercial use only. `WakeWord.kt` runs the same ONNX models with ONNX Runtime, and a test compares its scores with the Python version's.
- **Speech to text: Android's on-device recognizer**, in Indian English, then US English if the phone lacks it. English only, by the user's choice (December 2026). It needs Android 12, hence `minSdk` 31. There is no cloud fallback yet; if one is added it must be off until the user turns it on. sherpa-onnx is the alternative behind the same interface (`Ears`).
- **Smart path: the backend holds the conversation, the phone holds the power.** Claude only proposes tool calls. The model is Claude Opus 5.6 at low effort; it requires 30-day data retention at Anthropic. If it declines a request, another Claude model may answer (`fallbacks="default"`).
- **One conversation per command.** Within a command, messages are only added, never changed, because Claude's reasoning is tied to them. The last six commands of the past 15 minutes are kept in the backend's memory as plain text for follow-up questions, and left out while the phone is locked.
- **Names, not numbers.** Claude gets contact names and an id that works only during that command. The phone turns the id into a number, and a number that the user did not say is refused.
- **Backend tools ask the phone too.** `get_weather`, `save_memory` and `search_memories` run on the PC, but only after the phone's engine has allowed the call. Weather comes from Open-Meteo, which gets the name of the place.
- **The existing `/chat` route stays on NVIDIA.** History and memory code is shared, not copied.
- **Dart keeps running in the background** through a Flutter engine owned by the microphone service (`voiceMain` in `lib/main.dart`), so routing logic is not written twice. Hearing, speaking and confirming are native, because Dart is not trusted with them.
- **JARVIS takes turns:** the microphone is closed while it speaks, and every command needs the wake word. So it cannot hear itself, but it also cannot be interrupted by voice while speaking.

- **The fast path only acts when it is sure.** Two requests in one sentence, an unclear time or an out-of-range number do not match, and go to the smart path instead. A bare "7" means the next 7 o'clock; the reply always says which time was set.

## Voice flow

`ListeningService` (foreground service, microphone type) owns one `VoiceLoop`, which moves between these steps:

1. **Wait** for "Hey JARVIS" with `WakeWord`. Sound stays in memory.
2. **Listen** for one sentence. The microphone is handed to Android's recognizer; a beep says when to speak.
3. **Run**: start a voice session, let Dart match the words, and wait for the reply.
4. **Ask**, only for Tier 2: read the action out, then listen for "yes, <action>".
5. **Speak** the reply, then go back to waiting.

## Data flow

**Fast path:** transcript, grammar match, tool name and arguments, policy engine, phone, spoken result.

**Smart path (d):**
1. The phone sends the transcript and the names of the tools this command may use. The engine provides both, and holds back words that contain a code or password.
2. The backend calls Claude with those tools' schemas, and checks each tool call against the schema.
3. Each tool call goes to the phone, whose policy engine refuses it or runs it, asking the user first if needed, and returns the result.
4. This repeats until Claude answers, for at most 15 steps or 5 minutes. The reply streams back and is spoken sentence by sentence.

A tool call is run only from a complete reply. Nothing is retried after the phone has seen it.

### Connecting a phone

`python -m backend.phone.devices pair` prints a code that works once, for 10 minutes and 5 wrong tries. The phone trades it for a token. After an hour of use a token is replaced through the `X-Jarvis-Token` header, and the first use of the new one ends the old one. Unused tokens end after 30 days. MongoDB holds only hashes; the phone encrypts its copy with a key that cannot leave it.

The phone accepts only `https` addresses. Tailscale provides the certificate and keeps the address off the public internet:

```powershell
tailscale serve --bg 8001
```

## Latency budget

Targets, not measurements. Each is measured on the real phone in the milestone shown.

| Stage | Target | Measured in |
|---|---|---|
| Wake word detected | < 300 ms | c |
| Silence that ends a command | 500-700 ms | c |
| Final transcript | 100-400 ms | c |
| Fast path: transcript to action | < 300 ms | b |
| Smart path: transcript to first action | 1.5-4 s | d |

From the end of speech, a fast-path command should feel like about one second. Exact matches on partial transcripts can shorten that.

## Battery

Estimate: 1-2% per hour for always-on listening. Most of it is keeping the processor awake, not the model: openWakeWord's authors report 15-20 models in real time on one Raspberry Pi 3 core. To be replaced by an 8-hour test on the real phone (see the device checklist).

## Safety

See [guardrails.md](guardrails.md). In addition:

- Raw audio is never logged or stored.
- Command history goes to MongoDB as session `phone:<id>`, and can be turned off in the app. A command that used contacts, messages, the calendar, notes, notifications or the screen is saved only as the names of its tools. In others, long numbers are masked.
- Every phone route needs a token, including from the PC itself: a Tailscale proxy makes phone requests look local, so "trust localhost" would be unsafe. The routes in `backend/main.py` have no token, so **never** expose port 8000.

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
| d | Claude tool calling, tokens, history opt-out, calls, SMS, calendar, basic spoken confirmation |
| e | Screen control through AccessibilityService |
| f | Notifications, what is playing, sharing the newest photo or screenshot |
