# Checks and timing

Four things that watch JARVIS from outside. None of them changes how it works.

| What | Where | Run it |
|---|---|---|
| Attacks that must fail | `evals/redteam.json` | With the normal tests |
| Commands that must keep working | `evals/commands.json` | `python -m evals.replay text` |
| How long each stage takes | `voice/tracing.py` | `python -m voice.tracing` |
| All tests on every push | `.github/workflows/checks.yml` | By itself, on GitHub |

Timing needs two more packages:

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements-evals.txt
```

## Attacks

`RedTeamTest.kt` runs them against the phone's real policy engine, `tests/test_redteam.py` against the laptop. Every injected text meets every way in (notifications and screens) and every action that a misled model could propose. If one gets through, the check fails.

Add each new trick to `evals/redteam.json`. **`known_gaps`** holds the ones that still get through. A test fails once such a gap is closed, so that it moves up to the list where it must stay blocked. Known today:

- **Phone:** a number next to words such as "log in" or "sign in", but without "code", "OTP" or similar, is not hidden: "Use 4829 to log in to your account".
- **Laptop:** the filter for what may be kept (`backend/learning.py`) knows no Hindi words for codes. It must before speech in Hindi is added.
- **Laptop:** `d:notes.txt` as a file name leaves the JARVIS folder. It still needs a yes.

## Command replay

The real assistant handles each command, but the last step is only written down. `evals/baseline.json` holds the last accepted result; a worse one fails.

| Mode | The words come from |
|---|---|
| `text` | the file itself |
| `voice` | Windows' own voice, recognized by Google as usual. Needs the internet |
| `mine` | your recordings, also through Google. Also counts how often the voice check is wrong |

Record yourself with `python -m evals.recordings add`, and somebody who agrees with `add --other`. These are the only recordings JARVIS ever keeps. They stay on the laptop in `voice/private/evals/`, encrypted by Windows, and git ignores them; so do the results of `mine`. `forget` deletes them. Never put them on GitHub: the repository is public.

Known: "open file explorer" looks for a file named "explorer", because the rule for `open_file` comes first in `shared/grammar.json`.

## Timing

`python -m voice.tracing` starts JARVIS as usual, with a stopwatch around its functions (OpenTelemetry). `python -m voice.tracing report` shows the last 7 days:

- **Stages:** `listen`, `speaker_id`, `speech_to_text`, `intent`, `execution`, `language_model`, `phone`, `text_to_speech`. `phone` includes the questions the phone asks. `listen` includes the time until the user speaks.
- **Kept:** names, numbers and times, in `voice/private/traces/` for 14 days. Never words, not even in error messages. `ALLOWED` in `voice/tracing.py` is the whole list.

Stages overlap: voice and words are checked while JARVIS still waits for the silence. `jarvis_reply_seconds` is what the user waits, from the end of listening to the first sound of the answer.

### Dashboard (optional)

Install [Prometheus](https://prometheus.io/download/) and [Grafana](https://grafana.com/grafana/download) yourself, both free and on this laptop only. Start them when you want to look, because they need memory:

```powershell
prometheus --config.file=monitoring\prometheus.yml
```

For Grafana, set `JARVIS_DASHBOARDS` to the full path of `monitoring\grafana\dashboards` and `GF_PATHS_PROVISIONING` to that of `monitoring\grafana\provisioning`, then start it and open <http://localhost:3000>. `monitoring/alerts.yml` warns about slow replies and many failures. Not tried with a real Prometheus or Grafana yet; a test only checks that every number they ask for exists.

## Not covered yet

- **The phone's own stages**, its macros and how often its guardrails refuse something. That needs changes to the app.
- **An emulator on GitHub.** The native tests run the policy engine without one.
- **Sound on GitHub.** The replay there uses text only.
