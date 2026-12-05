<p align="center">
  <img src="docs/images/banner.png" alt="Coolhome Repair: my own app for my Philips AC">
</p>

<p align="center">
  <a href="#the-feature-i-actually-wanted-keep-same"><b>Keep same</b></a> ·
  <a href="#what-the-app-does">Features</a> ·
  <a href="#how-to-use-it">How to use it</a> ·
  <a href="#the-story">The story</a> ·
  <a href="#what-i-tried">What I tried</a> ·
  <a href="#building-it">Building</a>
</p>

<p align="center">
  <img alt="Android" src="https://img.shields.io/badge/Android-Jetpack%20Compose-3DDC84?logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin%20%2B%20Java-7F52FF?logo=kotlin&logoColor=white">
  <img alt="Offline tests" src="https://img.shields.io/badge/offline%20checks-22k%2B-2ea44f">
  <img alt="Not affiliated" src="https://img.shields.io/badge/not%20affiliated%20with-Philips-lightgrey">
</p>

# Coolhome Repair

**My own Android app for my Philips air conditioner.** I built it because the official Philips Coolhome app took my schedules away, and then my AC kept following them anyway.

It ended up as a full replacement for the official app: same account, same cloud, same AC. It's more honest about what the AC is actually doing, and it can do one thing the official app can't.

<p align="center">
  <img src="docs/images/home.png" width="230" alt="Home screen">
  <img src="docs/images/control.png" width="230" alt="AC control screen">
  <img src="docs/images/routines.png" width="230" alt="Automations">
</p>

> Screenshots are from the app's demo mode with a simulated AC, so they don't show my real account. The alarm banner is the demo pretending to have a fault.

---

## The short version

- I have a Philips wall-split AC, controlled by the **Philips Coolhome** app.
- The app was never great. You could never really tell whether the AC had actually done what you tapped.
- Then an update removed the part of the app where my schedules lived.
- The schedules didn't go away. They kept running in the cloud, so my AC kept turning itself on every single day, and there was nothing left in the app to stop it.
- So I took the app apart, found that everything was still there behind the scenes, and built my own app on top of the same cloud.
- Along the way I got the one thing I always wanted: **an automation that changes the AC only if it's already on.** "At 18:00, set 24°", but if the AC is off, it stays off. ([More on that below.](#the-feature-i-actually-wanted-keep-same))

---

## The feature I actually wanted: "Keep same"

This is a big part of why the app exists.

<p align="center">
  <img src="docs/images/keep-same.png" width="260" alt="Power: Turn on / Turn off / Keep same">
  <img src="docs/images/new-automation.png" width="260" alt="New automation menu">
</p>

In the official app, every automation step that touches the AC has to say **Turn on** or **Turn off**. There's no third option. So "at 18:00, set it to 24°" really means "at 18:00, **turn the AC on** and set it to 24°". If I'm out, or I'd switched it off on purpose, it comes on anyway. My evening schedule was exactly that, every day.

What I wanted is simple: if the AC is on at 18:00, change it to 24°. If it's off, leave it off.

The obvious way would be a condition: "at 18:00 **and** the AC is on". Coolhome won't allow that. For my model, the cloud's list of things an automation is allowed to check contains exactly one thing, the room temperature (`GET .../automation/ability/published` returns only `room_temp`). Power isn't on the list, so a "power is on" condition gets rejected. I tried it, and the save was refused.

The fix turned out to be simpler than that. An automation step is just a list of settings the cloud writes to the AC when it fires, and the official app always puts power in that list. So I leave power out. I tested it on the real AC: while it was off, I sent it only a temperature, no power. It **stayed off** and quietly stored the new temperature. That's exactly what I wanted:

- **On at 18:00?** It changes to 24°.
- **Off at 18:00?** It stays off. The next time I turn it on, it starts at 24°.

In the app, wherever you set an AC (new automations, editing existing ones, scenes, groups), **Power** has three choices: **Turn on / Turn off / Keep same**. Keep same just doesn't send power. There's also a shortcut under **+ › "Change an AC without turning it on"**, and routine cards show it as **Keep power**.

It still runs entirely in the Coolhome cloud like any other automation, so my phone doesn't need to be on. The cloud happily saves automations like this. The first real 18:00 run is the last thing I still want to see with my own eyes.

---

## What the app does

### Controlling the AC

<p align="center">
  <img src="docs/images/control.png" width="200" alt="Dial and modes">
  <img src="docs/images/comfort.png" width="200" alt="Comfort and care">
  <img src="docs/images/airflow.png" width="200" alt="Airflow, countdown, energy">
  <img src="docs/images/more.png" width="200" alt="More settings, timers, alarms, sleep curves">
</p>

- **A real thermostat dial.** Drag it or use − and +. The colour follows the mode, and it goes grey when the AC is off.
- **Everything the official control screen has**, with the same rules. Changing mode switches off the things the official app switches off (Eco, Sleep, the sleep curve, Turbo and Quiet where they don't apply). The temperature locks in Auto, Fan and Eco, and controls grey out while the AC is off or offline.
- **°C and °F**, using the official app's own conversion table rather than a formula, so 26 °C shows as 78 °F, exactly like the official app.
- **Comfort:** Eco, Sleep, Turbo, Quiet, display light. **Care:** Health, Dry, self-clean, 57 °C sterilise, with the official warnings.
- **Airflow, quick and precise:** one-tap up-down swing and "comfort air" (blows away from you), plus every direction the AC's schema lists: up-down fixed, swing, soft air, up (ceiling) or down (floor); left-right fixed, full swing, or swing over just the **left side** or **right side**. The official app never offers the side swings, so whether your unit follows them is something to check at the AC. Coolhome has no fin angle setting at all, so there's no way to read or set an exact fin position.
- **Timers** (switch on or off at set times) and **sleep curves** (hour-by-hour temperatures through the night, with a draggable chart), both running in the cloud.
- **Light and dark mode**, following your phone by default, or set to always light / always dark under Account › Appearance.
- **A status line** under the dial: self-cleaning, sleep curve running, or "Timer: on at 07:00".
- **Alarms** when the AC reports a fault, plus the alarm history.
- **For other models:** anything extra a model declares (gear/power level, countdown, humidity and so on) gets a control automatically, checked against that model's own limits. My AC doesn't have those, so the demo fakes a few to show it.

### Automations and scenes

- **Create them from scratch.** The official app had stopped letting me do that.
- **When:** a time (once, every day, chosen weekdays), or the room temperature going above or below something.
- **Do:** set an AC (with Power: Turn on / Turn off / **Keep same**), set a group of ACs, run a scene, or wait between steps.
- **Active hours:** only during the day, at night, in a time window, on certain days or dates.
- **Test run** before saving, **run history** per routine, favourite scenes on the home screen, scene icons.
- Every change follows the same safety routine: a full backup first, a check that nothing changed in the meantime, one send, then a read-back to confirm it stuck.

### Everything else the official app had

- **Account:** sign up, reset or change your password, edit your name, delete the account, several saved accounts.
- **Add an AC** over Bluetooth, or by scanning the QR code on the unit.
- **Sharing:** share an AC or a group with a QR code, see who has access, revoke it, accept shares by scanning.
- **Homes, rooms and members:** invite people, set roles, move ACs between rooms, favourites.
- **Messages and alerts:** the message centre, plus optional phone notifications for new messages. The app checks about every 15 minutes, since the official push notifications only reach the official app.
- **Help, feedback, privacy policy and terms.**

No screen sends you to the official app. You don't need it installed at all.

---

## How to use it

1. **Install** `coolhome-repair.apk` on your Android phone. You'll need to allow installing from unknown sources.
2. **Sign in** with your normal Philips Coolhome email and password, or create an account right in the app. Your password is never saved. The app keeps an encrypted session and renews it on its own.
3. **Your ACs show up on Home.** If you don't have one yet, tap **+** to add it over Bluetooth (put the AC in pairing mode first) or scan its QR code.
4. **Tap an AC** to control it. Everything you change shows "Sending…", then "Confirmed by the AC" once the AC itself reports it back.
5. **Routines tab → +** to make an automation or scene. For "change it only if it's on", pick **Change an AC without turning it on**, or set **Power → Keep same** on any step.
6. **Account tab** for your homes, rooms, members, sharing, messages, phone alerts, help and settings.

It works alongside the official app if you still have it installed, because they both talk to the same cloud.

---

## The story

### The AC and the app

The AC itself is fine. It's a Philips wall split, it cools the room, no complaints there.

Everything smart about it goes through **Philips Coolhome**. Elboni makes the app, and under the hood it runs on Quectel's IoT cloud. You sign in, your AC shows up, you get a dial, modes, fan speed, the usual. And there was a tab where you could set up automations: at this time, on these days, turn the AC on with these settings. Basically timers.

That timer part was the whole reason I cared about the app. I set up two:

- **Summer Morning**: every day at 08:00, turn on, cool, 19°, high fan
- **Summer Evening**: every day at 18:00, turn on, cool, 24°, high fan

Set it once, forget about it, the room is cool when you need it. That's the dream with these things.

### What bothered me, day to day

Even before the big problem, using the app always felt a bit off.

The main thing: **I never knew if what I was looking at was real.** You tap the temperature up, the number changes, and that's it. Did the AC get it? Is it already cooling to that? Or is the app just showing you what you asked for and hoping? There was no difference between "the AC confirmed this" and "you pressed this". For a remote control, that's kind of the one job.

Tapping quickly made it worse. Hit + a few times and you're just watching numbers and hoping the last one wins.

It also just felt slow and heavy for what it is. Open app, wait, look at a screen you don't fully trust, close app.

None of that is dramatic on its own. It's just constant small friction, from the thing that's supposed to control the temperature of the room I sleep in.

### The update that broke it

Then version 1.2.5 came out, and the **Scene** and **Statistics** tabs were just gone. Scene was where the automations lived. The changelog basically just said those sections were removed.

Annoying, but I figured my schedules were gone with it and I'd set things up some other way.

They weren't gone.

**The AC kept turning on. Every morning at 08:00, every evening at 18:00, every single day.** The schedules were still sitting in the Coolhome cloud, still active, still firing every day exactly like before. The only thing that had been removed was my ability to see them, change them or switch them off.

I could turn the AC off by hand after it came on, sure. Then the next scheduled time came around and it switched itself right back on. There was no screen, no setting, no button anywhere in the app that touched those schedules anymore. My AC was following a routine I had set up and no longer had any control over.

That's the moment it went from "this app is a bit annoying" to "okay, I'm fixing this myself".

Later versions improved some things, but I still didn't have my schedules back, and I still didn't trust what the app was showing me.

### Digging in

First I wanted to understand what had actually happened.

I downloaded a few versions of the Android app, 1.2.0, 1.2.4 and 1.2.5, from APKPure, decompiled them with jadx and compared them side by side.

What I found was almost funny. **The automation and scene code was all still in the latest version.** The screens for editing automations, the code that talks to the automation API, the scene models: it was all compiled into the app. They hadn't deleted the feature. They'd just unhooked those tabs from the navigation.

And the cloud side was still there too:

- `/v2/cep/enduserapi/automation/list`, `detail`, `save`, `edit`, `status`, `del`: list, read, create, edit, switch on/off, delete
- the matching scene endpoints, including running a scene
- `/v2/binding/enduserapi/...` for the device list, device info, renaming, and each product's schema (they call it the TSL: the list of everything that model can do)

So the feature I lost was a few screens away the whole time, the backend was still serving it, and my AC was still obeying it.



## What I tried

### Plan A: just put the tabs back

My first idea was the lazy one. Take the official APK, switch the tabs back on, rebuild it, install it.

It installed. Then on launch: **"Something went wrong."** That's Google Play's license check. The app notices it isn't the copy from the Play Store and refuses to run. I wasn't interested in fighting licensing checks, so I left the official app alone and moved on.

### Plan B: build my own app

If I can't fix their app, I can write one that talks to the same cloud. My AC doesn't care which app sends the request, as long as it's my account.

That meant figuring out each piece properly:

- **Signing in.** The app signs in to the same Coolhome cloud with my normal account. The client config it needs (the identifiers the official app uses to talk to the cloud) is pulled out of the official APK on my own phone with a small script, and isn't stored in this repo. My password is never saved. Each account's session (access and refresh token) is kept encrypted with Android's Keystore and renewed using the same refresh call the official app makes (worked out from its code; not yet tried against the live server). I can save more than one account and switch between them from the Account tab.
- **Live state.** The AC reports its state over MQTT, and I worked out the newer v2 feedback channel the official app uses. That's the source of truth: what the AC says it's doing.
- **What my model can actually do.** Instead of guessing, the app reads the product schema and builds the controls from it. If my model doesn't advertise a feature, there's no button for it.
- **The schedules.** List them, open them, see exactly what they do, edit them, switch them on and off, duplicate them, delete them. Same for scenes.

I was really careful with the real stuff, because these were the actual schedules controlling my actual AC:

- Before touching anything, I backed up every automation and scene in full.
- I tested creating, reading, renaming and deleting **only on a throwaway scene** I made for that purpose, never on my real ones, and never ran it.
- The first real control test was tiny: nudge the target from 19° to 19.5° and back to 19°, with the AC off, and watch the AC confirm each step through its own feedback.
- Then I did the thing that always felt broken in the official app: three quick taps up (19 → 20.5) and three quick taps down (20.5 → 19). Both ended up exactly where they should, confirmed by the AC.
- I also turned off the phone's wifi in the middle of things. The app stopped letting me send commands, didn't claim the AC was offline when it was just my phone, and picked everything back up when wifi came back.

And finally: **I could see my two schedules again.** Summer Morning, Summer Evening, right there, with their times and settings. After all those days of the AC switching itself on with no way to stop it, that felt very good.


## The state stuff (the part I actually care about)

The whole reason I didn't trust the official app was state, so this app is strict about it.

**Only what the AC confirmed counts.** The app keeps three things apart:

1. what the AC last reported,
2. what's saved from before, shown faded so you know it's old,
3. what you just asked for.

While a change is on its way you see "Sending to your AC…" and then "Waiting for the AC to confirm…". Once the AC reports it back, you see "Confirmed by the AC just now". If it doesn't confirm, it tells you, instead of quietly pretending.

Some other rules:

- **Quick taps are merged.** Hit + five times and it sends one clean change, not five requests racing each other.
- **No offline queue.** If the AC can't be reached, controls are disabled. Nothing gets saved up and fired off later when you've forgotten about it.
- **No automatic retries.** A retry can apply the same thing twice, so the app sends once and reports what happened.
- **The connection heals itself.** Every way the live link can fail ends in a retry, never a dead end. Retries start fast (½ s, 1 s, 2 s…). Switching between Wi-Fi and mobile data reconnects straight away. A freshly connected AC is asked for its state every few seconds until it answers. Opening an AC, tapping Retry now or touching a control while it isn't live reconnects immediately. You never have to close and reopen the app.
- **Old messages can't overwrite new ones.** Late, repeated or out-of-order messages from the cloud get ignored.

**Changing a schedule always goes the same way:**

1. Take a fresh, complete backup of all automations and scenes.
2. Check the one I'm changing still looks exactly like when I opened it. If it was changed somewhere else in the meantime (in the Philips app, say), stop.
3. Save the backup.
4. Send the change once.
5. Read everything back and check the change actually stuck.

If anything fails before step 4, the app says plainly that **nothing was changed**. If something goes wrong after sending, it says the change might have gone through and asks you to refresh before trying again, because I'd much rather have an honest "not sure" than a confident lie.


## What it can't do (yet)

Being honest about the gaps:

- **"Keep same" hasn't had its first real 18:00 run yet.** The cloud accepts it, and the AC behaves correctly when tested directly.
- **Energy charts.** The official app never actually uses the cloud's chart service, so I couldn't confirm what its options mean. Live power and running time show if your AC reports them.
- **Gear control** only appears for models that have it. Mine doesn't, and it can't even be viewed: my model's schema has no gear property, so the AC never reports one to the cloud.
- **Fahrenheit** works the way the official panel does it, but my unit runs in Celsius, so °F hasn't been tested on real hardware.
- **Bluetooth setup, QR binding, sharing, members and groups** are rebuilt from the official app's code and tested offline, but I haven't added a new AC or shared one for real yet.
- **Schedules run in the Coolhome cloud**, not on the phone. If their cloud goes down, so do the schedules.
- **Android only for now.** An iOS version (Compose Multiplatform or Flutter) is on the list.

---

## Building it

You need JDK 17–21 (Android Studio's bundled one works), the Android SDK (platform 36) and Python 3.

```bash
export JAVA_HOME=/path/to/android-studio/jbr
printf 'sdk.dir=%s\n' "$HOME/Android/Sdk" > local.properties

# The app needs the official app's client config. It's pulled from the
# official APK on your own phone and is deliberately not in this repo.
./tools/import-oem-config.sh          # or: tools/extract-auth-config.py path/to/coolhome.apk

./tools/build-companion.sh            # builds, runs the offline tests, outputs deliverables/coolhome-repair.apk
```

Offline tests on their own: `tools/test-core.sh`, `tools/test-model.sh`, `tools/test-automation.sh`. Together they're a bit over 20,000 checks, most of them for the QR code reader.

Debug builds have a **demo mode** with a simulated AC and sample routines, so the interface can be worked on without the real one (that's where the screenshots come from). Create an empty file called `demo-mode` in the app's files folder to turn it on. Release builds don't include it.

## Where things are

- `core/`: the state engine (what counts as confirmed, what's stale, merging quick taps). Plain Java, no Android.
- `app/src/main/java/net/coolhome/companion/`: cloud clients, MQTT, sessions, the routine safety steps.
- `app/src/main/java/net/coolhome/companion/ui/`: the interface (Jetpack Compose).
- `app/src/main/java/net/coolhome/companion/pairing/`: adding an AC over Bluetooth.
- `docs/`: protocol notes, state engine, automation safety, the original APK comparison and [the 0.4 technical notes](docs/0.4-technical-notes.md).

## Notes

- Personal project. Not affiliated with Philips, Elboni or Quectel.
- The client config, my account data, backups, the original APKs and the decompiled code are not in this repo.
- Some icons in `res/drawable*` come from the official Coolhome app; they belong to Philips / Elboni.
