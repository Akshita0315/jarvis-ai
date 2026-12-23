# CLAUDE.md

Guidance for Claude Code (and people) working in this repository.

## What this is

JARVIS is a personal voice assistant for Windows. It has five parts:

| Part | Location | State |
|---|---|---|
| Chat backend (FastAPI + MongoDB + an LLM hosted by NVIDIA) | `backend/`, `database/` | Implemented |
| Desktop voice client (wake word, speech, PC control) | `voice/` | Implemented, Windows only |
| Android app (Flutter + a Kotlin plugin) | `mobile_app/` | Milestones (a) to (f), plus the native policy engine. Works without the PC: offline commands including WhatsApp, and anything else through NVIDIA's language model if the user adds a key, including work inside ticked apps. Unit tested; mostly not tried on a phone yet. A linked laptop can send it commands through Firebase |
| Phone API (a second FastAPI app; Claude) | `backend/phone/` | Implemented, but the app no longer uses it |
| Shared tool catalog and phrases | `shared/` | Used by the phone app and the Windows client |

The chat backend and voice client are separate processes that talk over HTTP. The Android app needs neither; it must keep working without the PC. The design is in `docs/architecture.md`.

```
mic -> "Hey JARVIS" (openWakeWord, offline)
    -> record until silence -> Google speech recognition (online)
    -> sleep / exit phrase?      handled in assistant.py
    -> local PC command?         system_control.py   (never reaches the LLM)
    -> otherwise                 POST http://127.0.0.1:8000/chat
                                   -> MongoDB (history, memories) + NVIDIA LLM
    -> reply spoken by speaking.py (Windows SAPI5); the user can cut in
```

## Setup and running

Run everything from the repository root in PowerShell; `backend` and `database` are imported as top-level packages (there are no `__init__.py` files). The existing `.venv` uses Python 3.14.

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
```

`requirements.txt` is **incomplete**: these are imported by the code and present in the current `.venv`, but not listed. A fresh environment also needs:

```powershell
.\.venv\Scripts\python.exe -m pip install pymongo pyttsx3 SpeechRecognition sounddevice numpy openwakeword onnxruntime segno==1.6.6
```

Installed versions: pymongo 4.19.0, pyttsx3 2.99, SpeechRecognition 3.17.0, sounddevice 0.5.6, numpy 2.5.4, openwakeword 0.6.0, onnxruntime 1.32.0. openWakeWord also needs its model files (`hey_jarvis_v0.1.onnx` and the shared feature models) in its package's `resources/models` folder. They are there in the current `.venv`; in a new one, run `openwakeword.utils.download_models()` if they are missing.

Start the backend, then the voice client in a second terminal:

```powershell
.\.venv\Scripts\python.exe -m uvicorn backend.main:app --reload
```

```powershell
.\.venv\Scripts\python.exe -m voice.assistant
```

`python voice/assistant.py` also works, through an import fallback. FastAPI's interactive API docs are at `http://127.0.0.1:8000/docs`.

### Environment variables (`.env` in the root, git-ignored)

| Name | Needed | Purpose |
|---|---|---|
| `MONGODB_URI` | Yes, import fails without it | MongoDB Atlas connection string |
| `NVIDIA_API_KEY` | Yes, import fails without it | NVIDIA NIM API key |
| `ANTHROPIC_API_KEY` | Phone API only | Claude. Not needed after `ant auth login` |
| `JARVIS_LEARNING` | No | `off` keeps no episodes |
| `NVIDIA_MODEL` | No | Defaults to `deepseek-ai/deepseek-v4.1-flash` |
| `GEMINI_API_KEY` | Only for `test_gemini.py` | Left over from the earlier Gemini version |

The local `.env` also defines `GOOGLE_GENAI_HTTP_CLIENT`, which no project code reads. `.env.example` is out of date (it lists only `GEMINI_API_KEY`) and is itself ignored by the `.env.*` rule, so it is not in git. Never print or commit values from `.env`.

## Backend

- `backend/main.py`: creates the app and loads `.env` **before** importing the chat router. Keep that order.
- `backend/chat.py`: every chat and memory route, the system prompt, and the LLM call.
- `backend/store.py`: history and memory functions, shared with the phone API.
- `backend/phone/`: see "Phone API".
- `backend/learning.py`: how commands on the laptop went (`episodes`, kept 90 days), corrections for the system prompt, and the weekly numbers. `safe_words` drops anything that may be a message or a code.
- `database/connection.py`: one shared `MongoClient` and the collection handles.

| Route | Behaviour |
|---|---|
| `GET /` , `GET /health` | Static status; neither checks MongoDB or NVIDIA |
| `POST /chat` | Body `{message (1-10000 chars), session_id? (max 128)}`; returns `status`, `session_id`, `user_message`, `jarvis_response`, `memory_saved` |
| `POST /memory` | Body `{content (1-1000 chars)}`; exact duplicates are not saved again |
| `GET /memories` | All memories, newest first |
| `POST /episodes`, `DELETE /episodes`, `GET /learning/summary` | Used by the voice client; see `docs/learning.md` |
| `DELETE /memory/{memory_id}` | 400 for an invalid id, 404 if not found |

How `/chat` works:

1. A message starting with `remember that `, `remember this: ` or `save this: ` is stored as a memory. This happens before the LLM call, so it persists even if that call fails.
2. At the same time, it loads the last 20 messages of the session (`HISTORY_LIMIT`) and the newest 30 memories (`MEMORY_LIMIT`). Memories go into the system prompt built by `build_system_instruction`.
3. It calls NVIDIA through the `openai` SDK (`https://integrate.api.nvidia.com/v1`; `max_tokens` 1024, temperature 0.6, thinking disabled through `extra_body`).
4. Rate limits, 5xx and connection errors get up to 3 attempts, waiting 2s then 4s. The final failure is a 503 if retryable, otherwise a 502. An empty reply is not retried.
5. Both messages are saved only after a successful reply, and after it was sent. If saving fails, that is only printed.
6. `spoken` in the request asks for one to three short sentences. The voice client sets it.

### MongoDB (`jarvis_db`)

A `mongodb+srv://` hostname is looked up when `database/connection.py` is imported, so a wrong or deleted cluster stops the backend from starting at all (`ConfigurationError: The DNS query name does not exist`). To import the app without a database, for example to inspect routes, set `MONGODB_URI=mongodb://127.0.0.1:1` for that process.

| Collection | Fields / use |
|---|---|
| `messages` | `session_id`, `role`, `content`, `created_at` |
| `conversations` | `session_id`, `created_at`, `last_activity` |
| `memories` | `user_id`, `content`, `created_at` |
| `users`, `tasks` | Handles defined, not used |
| `phones`, `phone_pairing` | Phones that may use the phone API, and the current pairing code. Hashes only |
| `episodes` | `time`, `words`, `place`, `outcome`, `ms`, `correction` |
| `connection_tests` | Written by `test_mongodb.py` |

- Assistant messages are stored with role `model` (a Gemini convention) and mapped to `assistant` when read. Keep accepting both.
- A message pair shares one `created_at`; ordering relies on `_id` as the tie-breaker.
- The app is single-user: `user_id` is always `"default"`. Memories are shared across all sessions.
- No indexes are created in code.

## Phone API (`backend/phone/`)

**The Android app has not used this since December 2026**; it calls NVIDIA itself. Until it is removed: a separate app, because `backend/main.py` has no authentication: only this one may be reached from outside the PC.

```powershell
.\.venv\Scripts\python.exe -m uvicorn backend.phone.app:app --port 8001
```

The phone needs `https`. With Tailscale on the PC and the phone, `tailscale serve --bg 8001` provides it at `https://<pc>.<tailnet>.ts.net`. Add a phone with a one-time code:

```powershell
.\.venv\Scripts\python.exe -m backend.phone.devices pair
```

`list` and `revoke <id>` manage the phones.

- `app.py`: routes. `POST /phone/pair` is the only one without a token. `POST /phone/commands` starts a command and `POST /phone/commands/{id}/results` continues it with the phone's tool results. Both stream one JSON object per line: `text`, then `tools`, `done` or `error`.
- `devices.py`: codes and tokens.
- `assistant.py`: the Claude loop (`claude-opus-5-6`, low effort). Commands are kept in memory only, so run **one worker**. Within a command, never change earlier messages, the system prompt or the tools: Claude's thinking blocks are tied to them. Run tool calls only when `stop_reason` is `tool_use`.
- A new tool that returns other people's text belongs in `OUTSIDE_TEXT`. Add a tool to `PLAIN_TOOLS` only if its commands never contain private data, because those are saved to history in full.
- `weather.py`: Open-Meteo, no key.

Tests use the real SDK with a fake network. They set `MONGODB_URI` themselves and never reach a real service.

## Voice client

`voice/assistant.py`:

- Audio is 16 kHz mono int16. Wake-word frames are 1280 samples with a threshold of 0.5.
- `listen()` calibrates against background noise, waits up to 8s for speech, and stops after 1.2s of silence or 20s of audio. After 0.3s of silence, `EarlyHearing` already checks the voice and recognizes the words; if they are ready and do not sound unfinished ("remind me to"), 0.8s are enough. If the user goes on, that result is thrown away. Recognition uses Google's Indian English (`LANGUAGE`).
- After the wake word it stays in continuous conversation. Phrases such as "sleep" or "standby" return to wake-word mode; "stop", "exit", "quit" or "shutdown" end the program. These must match the whole phrase.
- The `session_id` is kept in `voice/private/conversation.txt`, so the conversation with the backend goes on after a restart. "Start a new conversation" replaces it.
- Only one copy may run (`is_only_copy`). Two hear the same words and send each command to the phone twice; the phone then drops the first without an answer, and the laptop waits 100 seconds.
- "Switch to laptop" or "Hey JARVIS" ends the talk with the phone (`BACK_TO_LAPTOP`, `ONLY_NAME`), and `CLOSES` ends the program; neither ever reaches the phone. "Hey JARVIS" is found offline in every recording that fails the voice check, so it works in any voice (`name_was_said`).
- `speak()` blocks until speech finishes or the user cuts in, and returns whether they did. `speak_whole()` cannot be cut short: use it for every question that needs a yes. It runs `speak_text.py` in a new process, which is also the fallback when the microphone cannot be opened meanwhile.
- `voice/speaking.py` makes the sound, plays it and listens in one stream, and takes JARVIS's own voice out of what it hears (`EchoCanceller`). `CutIn` says "yes" or "perhaps"; on "perhaps", JARVIS pauses for a second to hear whether somebody goes on talking. What was said over JARVIS is never recognized. The numbers were measured in simulated rooms (`tests/test_speaking.py`), not on many laptops: measure again before changing them.
- While a command runs, "Hey JARVIS" gives it up (`NameWatch`, `Interrupted`); on the phone too, through `end`. After a cut, "stop" only means be quiet.
- `UNANSWERED` keeps a command that got no answer, so "try again" or "proceed with the last command" repeats it. `LAST_SAID` is for "say that again".

`voice/learning.py`: reports each command to the backend in the background. `CORRECTION` must stay equal to the one in `backend/learning.py`; a test checks it. While a file question is open, "no, I meant …" is not rewritten, so it can never become a yes.

`voice/speaker_check.py`: recognises the user's voice offline (WeSpeaker ResNet34-LM, CC BY 4.0, in the git-ignored `voice/models/`). Run it as `python -m voice.speaker_check` with `learn`, `test`, `forget` or `download`.

- Until a voice is learned, anyone is heard. Afterwards `listen()` checks every recording **before** it goes to Google, and drops other voices. A yes to a pending action needs a closer match and at least 0.6s of speech.
- If a voiceprint exists but cannot be used, the assistant does not start. Never make it fall back to hearing everyone.
- The voiceprint (`voice/private/voiceprint.bin`, git-ignored) is encrypted by Windows for this account. Never save recordings or commit it.
- The wake word itself is not checked: anyone can wake JARVIS, but not command it. A good recording or a cloned voice can fool the check.

`voice/phone_link.py`: sends commands such as "open WhatsApp on my phone" to the user's phone, from any network. Run it as `python -m voice.phone_link` with `pair`, `test` or `unpair`; `docs/phone-link.md` has the setup.

- `route()` finds the device the user named, before `handle_local_command`. Without a name, the talk stays with the phone after a phone command (`TALKING_TO_PHONE` in `assistant.py`) until the user switches back, names the laptop, asks for something `is_only_for_here` or says "sleep"; `only_phone` words such as "call" start it. The phone gets the words, never tool calls, and its policy engine decides. `follow_up` in a command tells the phone that it goes on from the last one.
- Commands go out through Firebase Cloud Messaging, answers come back through the Realtime Database, both encrypted. `Envelope.kt` must do the same as `seal`/`unseal`: `shared/link_cases.json` is run by both test suites.
- Nothing is sent before the user's voice was learned. `sure` must stay the strict voice check: the phone sends messages on the strength of it.
- `voice/private/phone_link.bin` holds the pairing secret and the Firebase service account, encrypted by Windows. Never print or commit them, or the two downloaded Firebase files.

`voice/system_control.py`: `handle_local_command(text)` returns a string to speak, or `None` to pass the text to the LLM. Phrases are not matched here: `voice/command_grammar.py` matches them against `shared/grammar.json` and returns a tool name and arguments, and the `TOOLS` dictionary maps the tool to a function. Confirm and cancel words, and prompts for missing details, are still handled in `handle_local_command`.

| Say | Effect |
|---|---|
| `open <name>` | Tries app, then website, then folder, then file search |
| `open website <x>`, `open folder <x>`, `open <x> folder` | Opens that website or folder; `open website example.com` opens the address |
| `open file <name>` | Opens a match from Desktop, Documents or Downloads |
| `find file <x>`, `search files for <x>` | Lists up to 30 matches from those folders |
| `create file <name>`, `create note file <name>` | Creates an empty file (`.txt` by default) |
| `write to file <name>: <text>`, `add to file ...` | Appends text; needs a literal colon and the file extension |
| `delete file <name>` | Permanently deletes (no recycle bin) |
| `search <x>`, `search for <x>`, `google <x>`, `search web for <x>` | Opens a Google search |
| `confirm` / `yes`, `cancel` / `no` | Resolves the pending file operation |

Add apps, sites and folders through the `APPLICATIONS`, `WEBSITES` and `FOLDER_PATHS` dictionaries.

**Safety rules to preserve:** create, write and delete are limited to `~/Documents/JARVIS Files`, accept plain filenames only, never overwrite on create, and set `PENDING_ACTION` to wait for confirmation. New destructive commands should follow the same pattern.

## Android app (`mobile_app/`)

Goal: control the phone by voice, built in milestones (a) to (f). Read `docs/architecture.md` and `docs/guardrails.md` before changing the design, and update them when it changes. All of them, the policy engine and voice matching are written. Voice is English only.

**The guardrails are a hard requirement.** Everything JARVIS does to the phone goes through the native policy engine; Flutter, the backend and the language model can only propose. Never add a Pigeon method that changes the phone, confirms an action, turns JARVIS back on or loosens a rule. Never add an action from the Tier 3 list in `docs/guardrails.md`.

- `packages/jarvis_device/.../policy/`: the engine, in plain Kotlin without Android imports. `Action.kt` is the allowlist with each tier and `Tools.kt` checks the arguments. `PolicyEngine.kt` decides, `Sensitive.kt` finds codes and passwords (`redactExceptPrices` is for screens), and `AppGate.kt` says which apps may open. `Resolver.kt` turns names and ids into the real contact, number or event before the user is asked; it can only look things up. `People.soundingLike` finds a contact whose name was heard a little wrong; the question always reads out the real name.
- `packages/jarvis_device/.../`: `Safety.kt` builds the one engine, `AndroidPhone.kt` controls the phone (with `People.kt` and `PhoneCalendar.kt`), and `ConfirmActivity.kt` and `SafetyActivity.kt` are the only places a user can say yes or loosen a rule. The activity log never holds the user's own words.
- Screen control: `ScreenService.kt` is the accessibility service, which must never ask for events. `policy/ScreenActions.kt` holds the rules for what may be read, pressed and filled in, and `policy/ScreenControl.kt` checks them again right before acting, then returns the settled screen. `isOrdinary` decides what needs no yes when the user turned on "Use apps without asking each time" in Safety (`usesAppsFreely`, off by default); loosen it only if the user asks.
- Scrolling: `ScreenService.scroll` makes a real swipe up or down, the only gesture allowed, because Instagram accepts Android's scroll action without moving; `ScreenControl` then checks with `layout()` that something moved. `keep_scrolling` goes on after its command (`goOn`), and `docs/guardrails.md` lists what ends it. `Feed` in `ScreenActions.kt` finds the Reels and Shorts buttons; if that stops working after an app update, look there. "Hey JARVIS" ends it on both devices; on the laptop, `PHONE.is_scrolling` makes "stop" mean the scrolling and not close JARVIS.
- WhatsApp: `policy/ChatControl.kt` opens a chat by phone number, checks title, text and Send button right before pressing, and presses at most once. `ChatRules` in `policy/ChatActions.kt` finds the controls by WhatsApp's internal names (`entry`, `send`, `conversation_contact_name`, `message_text`, `status`, `date`); if sending or reading stops working after a WhatsApp update, look there. `policy/Memories.kt` keeps what the user asked to remember.
- Laptop: `link/` receives commands from the one linked laptop. `PushService.kt` drops everything that `Inbox` (in `Envelope.kt`) does not accept, `LinkService.kt` runs meanwhile, and `LaptopConversation.kt` asks and answers through the laptop; it may cancel but never say yes except through `answerSpoken`. `Origin.LAPTOP` has exactly the exceptions listed in `docs/guardrails.md`; add none without the user's approval. Firebase is set up at run time from the QR code, so there is no `google-services.json` in the project.
- Notifications: `NotificationService.kt` must never handle Android's events; it only looks when asked. `policy/NotificationActions.kt` holds the rules for what may be read out or answered, and `policy/NotificationControl.kt` checks the app before reading and the notification again before acting. `Pictures.kt` finds and shares the newest photo or screenshot.
- `packages/jarvis_device/.../voice/`: `VoiceLoop.kt` decides whose turn it is to hear or speak and is tested on the PC. It listens on after a reply (`keepsTalking` in Safety, on by default) while `chances` last, and lets the user interrupt. Never recognize words while JARVIS speaks: what it reads out could become a command. `Interruption.kt` only notices a voice; measure before changing its numbers. `WakeWord.kt` runs the openWakeWord models in `src/main/assets/wakeword/` (non-commercial licence, see `LICENSE.md` there). `ListeningService.kt` keeps it running, and `Microphone.kt` and `Voice.kt` are the Android parts. Never store, log or send sound or recognized words.
- The user's voice: `SpeakerCheck.kt` does the same as the laptop's `voice/speaker_check.py`, with the same model and limits; change both together. `UserVoice.kt` keeps the voiceprint and downloads the model, `LearnVoiceActivity.kt` teaches it. Once a voice is learned, `Recording.kt` records each sentence and passes it to Android's recognizer (`EXTRA_AUDIO_SOURCE`, not tried on the phone yet). If the voice cannot be checked, never fall back to hearing everyone.
- `packages/jarvis_device/.../learning/`: what JARVIS learned, in plain Kotlin; read `docs/learning.md` first. `Learning.kt` records and decides, `Phrasing.kt` matches words, `Selector.kt` finds buttons again, `PlanCheck.kt` checks a plan before it becomes a macro and `Replay.kt` repeats it through `engine.submit`. It must never get access to the allowed apps, tiers, dry run or confirmations. A new tool is not learned until it is added to `REPEATABLE` in `PlanCheck.kt`. `LearningFile.kt` keeps it encrypted. `lib/learning_page.dart` can show and delete, never add.
- `lib/tools/tool_executor.dart`: sends proposals to the engine. It decides nothing.
- `lib/router/command_matcher.dart` and `spoken_values.dart`: match a phrase offline and turn spoken numbers, times and dates into arguments. An unclear or impossible value means no match, so the phrase is left for the smart path.
- `lib/router/fast_path.dart`: match, ask for what is missing, find where a contact's name ends, propose, and word the reply. Asking goes through `VoiceLoop.askMore`; an answer never counts as a yes. `command_router.dart` uses it first, then learned steps (`replay`), then the smart path, and always ends with `finishCommand`.
- `lib/smart/`: the optional language model loop. `nvidia.dart` is the HTTP client, `smart_path.dart` the tool loop, `prompt.dart` the system prompt and the note for commands heard without the wake word. Words sent to it must come from `forModel`, which holds back codes and passwords. Run tool calls only when `finish_reason` is `tool_calls`. Keep reasoning on: without it the model makes up prices and picks wrong tools. The one exception is `quick`, for a first step that `_isSafe` can check; do not widen it without measuring. `onlyResult` opens a single search result without the model. `inventedNumber` catches numbers that no tool returned, and `firstPageNote` makes the model check a number it took from an app's first page (it gave NIFTY 50 as a stock's price). `search_in_app` exists only here: it runs `open_app`, `read_screen`, `tap_element` and `type_text` without asking the model in between, and each still goes to the engine. An app opens where it was left, so it presses back until it finds a search. `ToolExecutor` fills in "him" and "the same message"; the model is never told the name. A follow-up such as "and Infosys" stays in the app of the last command (`goesOn`, `stillInNote`). After a question of the model, the next words skip the offline phrases (`takesAnswer`) and come with the question (`answerNote`): without it, the model greeted the user back instead of sending "hello". A new tool that returns other people's text belongs in `_outsideText`.
- The user types their own NVIDIA key in the app (`lib/ai_page.dart`); it is stored encrypted by `SecretStore`.
- `lib/tools/weather.dart`: Open-Meteo, called after the engine allowed `get_weather`.
- `lib/command_box.dart` runs typed commands, limited to Tier 0 and 1. `lib/voice.dart` answers spoken ones; it runs in `voiceMain`, a second Flutter engine without a screen.
- `lib/setup_item.dart`: permissions the user must grant, through `permission_handler`.

`shared/tools.json` describes every planned capability (schema, platforms, milestone; `tier` for the phone, `confirm` for Windows). It does not permit anything: a phone tool exists once Kotlin has an `Action` for it, and a test keeps the tiers equal. `shared/` has a `pubspec.yaml` only so Flutter can bundle the JSON.

`shared/grammar.json` holds the offline phrases for the phone and Windows. The first matching rule wins, so **order matters**. A rule's `ask` holds questions for missing arguments; the `to_message` slot is a name and a message with nothing between them. There are two matchers, Dart and Python (which has only the slot types Windows needs). `shared/grammar_cases.json` is run by both test suites: add cases there whenever you change a phrase.

To add a phone tool: check its catalog entry, add an `Action` with its tier, parse it in `Tools.kt`, run it in `ActionRunner.kt` through `PhoneControls`, then add a reply in `fast_path.dart` and phrases in `grammar.json` (or a sample in `ToolsTest.kt` if it has none), and tests. Add Tier 2 tools to `Tools.needYes`. Regenerating Pigeon is not needed.

After editing the Pigeon file, regenerate (never edit `*.g.dart` or `*.g.kt`):

```powershell
cd mobile_app\packages\jarvis_device
dart run pigeon --input pigeon/device_api.dart
```

Run on a phone with USB debugging, or build an APK, from `mobile_app`:

```powershell
flutter run
flutter build apk --debug
```

`minSdk` is 31 (Android 12). `compileSdk` is 37 because `permission_handler` needs it; if Gradle reports `Failed to find target with hash string 'android-37.0'`, check that `platforms\android-37.0` in the SDK contains `android.jar` and reinstall that platform if not. Gradle's heap in `android/gradle.properties` is lowered from Flutter's 8 GB default because the development PC has under 8 GB of RAM.

Inside the Claude desktop app's own shell, Gradle fails with `Unable to establish loopback connection` (Java cannot create a socket in the temp folder there; a normal terminal is fine). Set this for that shell first; the inner quotes matter when the user folder has a space in its name:

```powershell
$env:JAVA_TOOL_OPTIONS = "-Djdk.net.unixdomain.tmpdir='$env:USERPROFILE\.gradle'"
```

The earlier native scaffold is in git at commit `556a4e8`.

## Tests

Automated tests:

```powershell
.\.venv\Scripts\python.exe -m unittest discover -s tests
```

```powershell
cd mobile_app
flutter analyze
flutter test
```

Native tests: the policy engine, the voice loop and the real wake word models on synthetic speech (needs one earlier `flutter pub get`, and `JAVA_HOME` set to a JDK such as `C:\Program Files\Java\jdk-23`; does not build the app):

```powershell
cd mobile_app\android
.\gradlew.bat :jarvis_device:testDebugUnitTest
```

Checks that watch from outside (`docs/evals.md`): `evals/redteam.json` holds attacks that both test suites run and that must all fail; add every new trick there, and never remove one to make a test pass. `evals/replay.py` compares what commands do with `evals/baseline.json`. `python -m voice.tracing` starts JARVIS with a stopwatch: `attach()` wraps functions of `voice/assistant.py` by name, so renaming one means changing it there too. It may never write down words. `.github/workflows/checks.yml` runs everything on each push and needs no secrets. Timing needs `requirements-evals.txt`, and so do the tests.

`tests/` holds Python tests (standard `unittest`; pytest is not installed). Device behaviour is checked by hand with `docs/device-checklist.md`. The root `test_*.py` files are manual scripts that act on import, so **do not run bare `pytest`** here: it would collect them.

| Script | What it really does |
|---|---|
| `test_mongodb.py` | Pings Atlas and **inserts a document** into the live database |
| `test_nvidia_models.py` | Sends a real NVIDIA request, using a hardcoded Nemotron model rather than `NVIDIA_MODEL` |
| `test_gemini.py` | Sends a real Gemini request (legacy) |
| `test_tts.py`, `test_ai_tts.py` | Speak a phrase aloud |

When testing `system_control.py`, stub `subprocess.Popen`, `webbrowser.open` and `os.startfile`; otherwise it opens real windows.

## Known issues

- "yes" with nothing pending gets "There is no pending action to confirm" instead of reaching the LLM, which breaks yes/no replies in conversation.
- `get_managed_file` blocks slashes but not drive prefixes: `d:foo.txt` resolves outside the managed folder.
- The voice client times out after 60s, but the backend allows 60s per attempt plus retries, so the client can give up while the backend is still working and later saves the reply.
- The chat API (port 8000) has no authentication. Do not expose it beyond localhost.
- Some backend error responses include raw upstream error text.
- `main.py` still describes the app as "powered by Google Gemini"; it uses NVIDIA.
- `google-genai` is used only by `test_gemini.py`; `litellm` and `boto3` are not imported by project code.

## Conventions

- Python: 4-space indent, snake_case, banner comments between sections, `print` for logging. Voice code reports errors by speaking or printing them so the loop stays alive.
- `README.md` (title only) and `requirements.txt` are UTF-16. Preserve the encoding when editing, or convert deliberately; tools expecting UTF-8 will show garbage. PowerShell 5.1's `pip freeze > requirements.txt` can produce this.
