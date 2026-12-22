# JARVIS phone control: architecture

Control an Android phone by voice. Common commands run on the phone with no network; everything else goes to the FastAPI backend, where Claude picks tools and the phone runs them.

**Status:** milestones (a) and (b) and the policy engine are written and unit tested. Milestone (a) has been installed and opened on a phone; nothing has been through the device checklist yet. Everything marked (c) to (f) is design, not code. What JARVIS may do, and how that is enforced, is in [guardrails.md](guardrails.md).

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
| Assistant endpoint (d) | `backend/` | Requests made by the phone, with streamed replies, so the backend cannot start anything. Runs the Claude tool loop; the phone decides on each call |

### Decisions

- **Wake word: openWakeWord.** Picovoice ended Porcupine's free tier on 30 June 2026 and has no personal plan. The "hey jarvis" model is the one the Windows client uses. It is licensed CC BY-NC-SA 4.0, so non-commercial use only.
- **Speech to text: Android's on-device recognizer first**, sherpa-onnx as the alternative behind the same interface. The on-device recognizer needs Android 12, hence `minSdk` 31. It may not report confidence, so an empty or unmatched result can also trigger the cloud fallback, which the user can turn off.
- **Smart path: the backend holds the conversation, the phone holds the power.** Claude only proposes tool calls. The model is Claude Opus 5.6 at low effort; it requires 30-day data retention at Anthropic.
- **The existing `/chat` route stays on NVIDIA.** History and memory code is shared, not copied.
- **Dart keeps running in the background (c)** through a Flutter engine owned by the microphone service, so routing logic is not written twice.

- **The fast path only acts when it is sure.** Two requests in one sentence, an unclear time or an out-of-range number do not match, and go to the smart path instead. A bare "7" means the next 7 o'clock; the reply always says which time was set.

## Data flow

**Fast path:** transcript, grammar match, tool name and arguments, policy engine, phone, spoken result.

**Smart path (d):**
1. The phone sends the transcript and the names of the tools it can run now.
2. The backend adds memories and recent history and calls Claude with those tools' schemas.
3. Each tool call goes to the phone, whose policy engine refuses it or runs it, asking the user first if needed, and returns the result.
4. This repeats until Claude answers. The reply streams back and is spoken.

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

Estimate: 1-2% per hour for always-on listening. Most of it is keeping the processor awake, not the model: openWakeWord's authors report 15-20 models in real time on one Raspberry Pi 3 core. Milestone (c) replaces this with an 8-hour test on the real phone.

## Safety

See [guardrails.md](guardrails.md). In addition:

- Raw audio is never logged or stored.
- Command history goes to MongoDB with numbers and message text removed, and can be turned off.
- Every backend route needs a per-device token, including from the PC itself: a Tailscale proxy makes phone requests look local, so "trust localhost" would be unsafe.

## Android limits

- **After a reboot** Android 14+ will not let an app start microphone listening from the background. The user taps a notification once.
- **Accessibility:** Google Play restricts AccessibilityService use, and Android 17's Advanced Protection mode blocks it for apps that are not accessibility tools. This app is for personal sideloading.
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
| f | Notifications |
