# Learning

JARVIS gets faster and more accurate with use. The phone and the laptop learn separately, because the phone has to work without the laptop.

| | Phone | Laptop |
|---|---|---|
| Where | One encrypted file on the phone, not backed up | MongoDB, collection `episodes` |
| Learns | Macros, phrases, corrections, preferences, best routes | Corrections and the weekly numbers |
| Code | `packages/jarvis_device/.../learning/` | `backend/learning.py`, `voice/learning.py` |
| Turn off | **Jarvis memory** in the app | `JARVIS_LEARNING=off` in `.env`, then restart the backend |
| Delete all | **Reset learning** on the same page | `DELETE /episodes` |

There is no vector database. Similar commands are found by comparing groups of three letters, which needs no model and no network and is enough for at most 1000 short commands.

## The phone

Every command becomes an **episode**: the words, app and its version, steps, how each step was done, times, and whether it worked, failed, was cancelled or was corrected. Native code records it from what passes through the policy engine. Flutter only says how the command ended.

**From success**
- After the language model did the same thing in the same way three times, the steps become a **macro**. "Price of Infosys on Groww" then also covers "price of TCS on Groww". Commands of one simple step, such as the torch, become a phrase after the first time.
- A macro is first checked as a dry run (`PlanCheck.kt`): known tools, allowed app, nothing that is only good once, such as a date.
- Repeating a macro needs no model. If the user asked for something that is on the screen, one short request words the answer, instead of one for each step. Without a network, JARVIS says that it is on the screen.
- If several entries fit equally well, JARVIS does not guess: the model decides.
- The model gets up to four similar earlier commands as examples, and which route works better in this app.

**From failure**
- A button that is gone is looked for by its text, internal name, kind and place. One clear match updates the macro. After two failures in a row the macro is turned off, and needs three new successes.
- A failed step keeps the outline of the screen: kinds of elements, internal names and short button labels, never other text.
- A route that failed four times in a row in an app is no longer used for its macros.

**From the user**
- "No, I meant …", "wrong app" and "do it like this: …" correct the last command, if it was in the past ten minutes. A macro behind it is turned off, and the right way becomes the first example for similar commands.
- Preferences: the music app, usual volume and favourite places after three of the last five choices, and a nickname after the user named somebody else for it. JARVIS asks once, and saves only after a spoken yes, which native code hears itself.

**Looking after it:** episodes expire after 90 days unless an active macro needs them. Macros unused for 60 days are turned off. Once a week a summary goes to the activity log; **Jarvis memory** always shows the current one.

Routes that exist: `INTENT` (Android's own ways), `ADAPTER` (code made for one app, such as WhatsApp and Reels) and `ACCESSIBILITY` (reading and pressing). There are no app shortcuts and no image recognition in this project.

The limits are in [guardrails.md](guardrails.md#learning).

## The laptop

`voice/assistant.py` reports each command to `POST /episodes` in the background: the words, where it ran, whether it was answered and how long it took. For the phone, "worked" means that the phone answered, and the phone keeps the details. The backend drops the words of anything that may hold a message or a code. It keeps episodes for 90 days.

`/chat` gets up to three similar earlier commands that the user corrected. `GET /learning/summary` returns the last seven days in numbers.
