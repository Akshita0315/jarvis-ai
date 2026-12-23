# Linking the laptop and the phone

With the link, you can tell the laptop "open WhatsApp on my phone", from any network. Without it, both keep working on their own.

**Status:** unit tested on both sides, and in use with a real Firebase project and phone. A WhatsApp message was sent through it. Calling through the link has not been tried yet.

## How a command travels

```mermaid
sequenceDiagram
  participant L as Laptop
  participant F as Firebase (Google)
  participant P as Phone
  L->>L: Is it the user's voice?
  L->>F: Push message, encrypted
  F->>P: Wakes JARVIS
  P->>P: Decrypts, then the policy engine decides
  P->>F: Answer in the Realtime Database, encrypted
  F->>L: The laptop reads and speaks it
```

The laptop only passes on words. The phone understands them the same way as words spoken to it, and its [guardrails](guardrails.md#commands-from-the-laptop) decide.

- **Secret:** 32 random bytes that only the QR code carries. Each direction has its own AES-256-GCM key. Google sees when something was sent and how long it was, not what it says.
- **Old messages:** the phone takes each message once, and only within 20 seconds. If a clock is off by more than that, the phone stays silent: turn on automatic time on both.
- **Answers** are deleted once the laptop has read them.
- **On the laptop**, the link is in `voice/private/phone_link.bin`, encrypted by Windows for this account and ignored by git. **On the phone**, it is encrypted with a key that cannot leave it.

Code: `voice/phone_link.py`, and `link/` in the Kotlin plugin. `shared/link_cases.json` keeps their encryption equal.

## What you can say

| Say to the laptop | What happens |
|---|---|
| "... on my phone" (at the start or end, or before "and ...") | Runs on the phone |
| Calls, messages, WhatsApp, the torch | Runs on the phone, without naming it |
| "search my phone for ...", "is my phone charging" | Runs on the phone. The search covers apps, contacts and pictures by name, not documents |
| Anything after a phone command, such as "Tata Motors" when it asked which stock | Runs on the phone too |
| "... on my laptop", files, folders, Notepad, Paint, File Explorer or VS Code | Runs on the laptop, and the talk stays there |
| No device, before any phone command | Runs on the laptop |

So name the phone once, then talk normally. "Sleep" ends the talk with the phone; the next command without a device is for the laptop.

The laptop must know your voice first: `python -m voice.speaker_check learn`. It never sends anything to the phone without that.

## Setting it up

### 1. Create the Firebase project (free)

1. Open <https://console.firebase.google.com> with your own Google account and create a project. Google Analytics is not needed.
2. **Realtime Database**: create one, choose a location near you, and start in **locked mode**.
3. In its **Rules** tab, replace everything with this and publish:

   ```json
   {
     "rules": {
       ".read": false,
       ".write": false,
       "boxes": {
         "$box": {
           "$command": {
             "$part": {
               ".write": "!data.exists() && newData.isString() && newData.val().length < 30000 && $box.matches(/^[0-9a-f]{64}$/) && $part.matches(/^r[0-9]{1,15}$/)"
             }
           }
         }
       }
     }
   }
   ```

   Nobody can read, change or delete anything through these rules. They only let the phone add an answer; the laptop uses its own key, which is not bound by them. A stranger who knows the address could add junk, which is ignored, but cannot read or fake an answer.
4. **Project settings, General**: add an **Android** app with the package name `com.jarvis.jarvis_mobile`. Download `google-services.json` and skip the other steps. Do this after creating the database, so that the file holds its address.
5. **Project settings, Service accounts**: choose **Generate new private key**. This file gives full access to the Firebase project. Never share it or put it in git.

### 2. Link the two

On the laptop, from the repository root:

```powershell
.\.venv\Scripts\python.exe -m voice.phone_link pair "$HOME\Downloads\google-services.json" "$HOME\Downloads\<the other file>.json"
```

On the phone: **Safety**, **Link a laptop**, fingerprint or PIN, **Scan the code**. Then delete both downloaded files.

```powershell
.\.venv\Scripts\python.exe -m voice.phone_link test
```

This prints the phone's battery level.

To end the link, choose **Unlink** in Safety on the phone. That works at once, even if the laptop was stolen. If it was, also delete the key under Service accounts.

## If the phone does not answer

- Run JARVIS in one window only. Two copies cancel each other's commands. A second one now refuses to start.
- Open JARVIS on the phone once. Android delivers nothing to an app that was force-stopped.
- Allow **Display over other apps** and **Unrestricted battery** in JARVIS setup.
- Check that both clocks are set automatically.
