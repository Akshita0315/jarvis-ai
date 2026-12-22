# Manual device checklist

Run on a real phone after each milestone. Note the phone, Android version and date.

## Milestone (a)

- [ ] `flutter run` installs the app and it opens without errors.
- [ ] Battery level and charging state match the status bar, including after plugging in and pulling down to refresh.
- [ ] The flashlight switch turns the torch on and off.
- [ ] Turn the torch on from quick settings with the app in the background, then return: the switch shows on.
- [ ] With the camera app holding the camera, the switch shows a message instead of crashing.
- [ ] Each Allow button opens the right prompt or settings screen, and a tick appears on return.
- [ ] Refuse the microphone twice, then tap Allow: the app's settings page opens.
- [ ] Everything above works in airplane mode.

## Milestone (b)

Type each command in the Command box. Note the time shown under each reply; the target is under 300 ms.

- [ ] In Setup, allow Do Not Disturb access and Modify system settings; both show a tick on return.
- [ ] `turn on the torch`, `battery`.
- [ ] `volume 50`, `volume up`, `mute`, `set ringtone volume to 80`: the phone's volume changes to match.
- [ ] `set brightness to 50`: the slider in quick settings sits near the middle. Then `dim the screen`.
- [ ] `turn on do not disturb`, then off.
- [ ] With music playing: `pause`, `play`, `next song`.
- [ ] In Safety, choose WhatsApp, Maps and one app with an unusual name. Then `open whatsapp`, `open google maps` and the third app.
- [ ] `open wifi settings`, `turn off bluetooth`: the right screen opens.
- [ ] `set an alarm for 6 am every weekday`, `set a timer for 1 minute`: both appear in the clock app. Delete the alarm.
- [ ] `remind me in 2 minutes to stretch`, then close the app: the notification arrives on time. Repeat with a restart in between.
- [ ] `search for red pandas`, `navigate to India Gate`, `open example.com`.
- [ ] `write a poem`: says it cannot do that offline yet.
- [ ] Airplane mode: everything except search, maps and websites still works.

## Guardrails

Open **Safety** by tapping the "JARVIS is on" row.

- [ ] A "JARVIS is on" notification with a Stop button is always there (Android 14+ lets you swipe it away; it returns when the app opens).
- [ ] Stop from the notification while another app is open: `turn on the torch` is then refused. The same with the app's Stop button and by typing `jarvis stop`.
- [ ] Turning JARVIS back on asks for your fingerprint or PIN. Cancel it: JARVIS stays stopped. Restart the phone: still stopped.
- [ ] Choose apps: payment, bank and password apps, Settings and the Play Store are greyed out as protected. Ticking an app asks for your fingerprint or PIN; unticking does not.
- [ ] `open camera` before ticking it, `open google pay`, `open settings`: all refused with a reason.
- [ ] Practise a confirmation: Confirm works; Cancel, Back, Home and waiting 15 seconds all do nothing.
- [ ] Let it run out 3 times: the fourth try says to wait 10 minutes. The torch still works.
- [ ] Dry run on: `volume 30` and `torch on` say what they would do and change nothing. Turning it off asks for your fingerprint or PIN.
- [ ] `search for my otp is 482913`: refused. The number is not in the activity log.
- [ ] `open example.com` opens the browser, not another app.
- [ ] The activity log shows all of the above, without search words or reminder text.
- [ ] Force-stop the app and open it again: no action repeats.
