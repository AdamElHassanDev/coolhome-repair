# Coolhome Repair

My own Android app for my Philips air conditioner. I built it because the official app took my schedules away, and then my AC kept following them anyway.

---

## The short version

- I have a Philips wall-split AC, controlled by the **Philips Coolhome** app.
- The app was never great. You could never really tell whether the AC had actually done what you tapped.
- Then an update removed the part of the app where my schedules lived.
- The schedules didn't go away. They kept running in the cloud, so my AC kept turning itself on every single day, and there was nothing left in the app to stop it.
- So I took the app apart, found that everything was still there behind the scenes, and built my own app on top of the same cloud.
- And it does the one thing I always wanted and the official app can't: **an automation that changes the AC only if it's already on.** "At 18:00, set 24°", but if the AC is off, it stays off. More on that [below](#the-feature-i-actually-wanted-keep-same).

The rest of this is the long version.

---

## The AC and the app

The AC itself is fine. It's a Philips wall split, it cools the room, no complaints there.

Everything smart about it goes through **Philips Coolhome**. Elboni makes the app, and under the hood it runs on Quectel's IoT cloud. You sign in, your AC shows up, you get a dial, modes, fan speed, the usual. And there was a tab where you could set up automations: at this time, on these days, turn the AC on with these settings. Basically timers.

That timer part was the whole reason I cared about the app. I set up two:

- **Summer Morning**: every day at 08:00, turn on, cool, 19°, high fan
- **Summer Evening**: every day at 18:00, turn on, cool, 24°, high fan

Set it once, forget about it, the room is cool when you need it. That's the dream with these things.

## What bothered me, day to day

Even before the big problem, using the app always felt a bit off.

The main thing: **I never knew if what I was looking at was real.** You tap the temperature up, the number changes, and that's it. Did the AC get it? Is it already cooling to that? Or is the app just showing you what you asked for and hoping? There was no difference between "the AC confirmed this" and "you pressed this". For a remote control, that's kind of the one job.

Tapping quickly made it worse. Hit + a few times and you're just watching numbers and hoping the last one wins.

It also just felt slow and heavy for what it is. Open app, wait, look at a screen you don't fully trust, close app.

None of that is dramatic on its own. It's just constant small friction, from the thing that's supposed to control the temperature of the room I sleep in.

## The update that broke it

Then version 1.2.5 came out, and the **Scene** and **Statistics** tabs were just gone. Scene was where the automations lived. The changelog basically just said those sections were removed.

Annoying, but I figured my schedules were gone with it and I'd set things up some other way.

They weren't gone.

**The AC kept turning on. Every morning at 08:00, every evening at 18:00, every single day.** The schedules were still sitting in the Coolhome cloud, still active, still firing every day exactly like before. The only thing that had been removed was my ability to see them, change them or switch them off.

I could turn the AC off by hand after it came on, sure. Then the next scheduled time came around and it switched itself right back on. There was no screen, no setting, no button anywhere in the app that touched those schedules anymore. My AC was following a routine I had set up and no longer had any control over.

That's the moment it went from "this app is a bit annoying" to "okay, I'm fixing this myself".

Later versions improved some things, but I still didn't have my schedules back, and I still didn't trust what the app was showing me.

## Digging in

First I wanted to understand what had actually happened.

I downloaded a few versions of the Android app, 1.2.0, 1.2.4 and 1.2.5, from APKPure, decompiled them with jadx and compared them side by side.

What I found was almost funny. **The automation and scene code was all still in the latest version.** The screens for editing automations, the code that talks to the automation API, the scene models: it was all compiled into the app. They hadn't deleted the feature. They'd just unhooked those tabs from the navigation.

And the cloud side was still there too:

- `/v2/cep/enduserapi/automation/list`, `detail`, `save`, `edit`, `status`, `del`: list, read, create, edit, switch on/off, delete
- the matching scene endpoints, including running a scene
- `/v2/binding/enduserapi/...` for the device list, device info, renaming, and each product's schema (they call it the TSL: the list of everything that model can do)

So the feature I lost was a few screens away the whole time, the backend was still serving it, and my AC was still obeying it.

## Plan A: just put the tabs back

My first idea was the lazy one. Take the official APK, switch the tabs back on, rebuild it, install it.

It installed. Then on launch: **"Something went wrong."** That's Google Play's license check. The app notices it isn't the copy from the Play Store and refuses to run. I wasn't interested in fighting licensing checks, so I left the official app alone and moved on.

## Plan B: build my own app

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
- **Old messages can't overwrite new ones.** Late, repeated or out-of-order messages from the cloud get ignored.

**Changing a schedule always goes the same way:**

1. Take a fresh, complete backup of all automations and scenes.
2. Check the one I'm changing still looks exactly like when I opened it. If it was changed somewhere else in the meantime (in the Philips app, say), stop.
3. Save the backup.
4. Send the change once.
5. Read everything back and check the change actually stuck.

If anything fails before step 4, the app says plainly that **nothing was changed**. If something goes wrong after sending, it says the change might have gone through and asks you to refresh before trying again, because I'd much rather have an honest "not sure" than a confident lie.

## The feature I actually wanted: "Keep same"

This is a big part of why the app exists.

In the official app, every automation step that touches the AC has to say **Turn on** or **Turn off**. There's no third option. So "at 18:00, set it to 24°" really means "at 18:00, **turn the AC on** and set it to 24°". If I'm out, or I'd switched it off on purpose, it comes on anyway. My Summer Evening schedule was exactly that.

What I wanted is simple: if the AC is on at 18:00, change it to 24°. If it's off, leave it off.

The obvious way would be a condition: "at 18:00 **and** the AC is on". But Coolhome won't allow that. For my model, the cloud's list of what an automation may check contains exactly one thing, the room temperature (`GET .../automation/ability/published` returns only `room_temp`). Power isn't on it, so a "power is on" condition is rejected. I tried it and the save was refused.

The fix turned out to be simpler. An automation step is just a list of settings the cloud writes to the AC when it fires, and the official app always puts power in that list. So I left power out. I tested it on the real AC: while it was off, I sent it only a temperature, no power. It **stayed off** and stored the new temperature. That's exactly the behaviour I wanted:

- **On at 18:00?** It changes to 24°.
- **Off at 18:00?** It stays off, and the next time I turn it on it starts at 24°.

In the app, wherever you set an AC (new automations, editing existing ones, scenes, groups), Power has three choices: **Turn on / Turn off / Keep same**. Keep same sends no power at all. There's also a shortcut under **+ › "Change an AC without turning it on"**.

It still runs entirely in the Coolhome cloud, like any other automation, so the phone doesn't need to be on. The cloud accepts saving an automation like this. Its first real 18:00 run is the last thing to see with my own eyes.

## 0.5: making it actually nice

Version 0.4 worked. It also looked like a debug tool: functional, cramped, and not something you'd enjoy opening every day. So for 0.5 I rebuilt the whole interface in Jetpack Compose and tried to make it something I'd actually like using.

- **A real thermostat dial.** Drag it or use the − and + buttons. The colour follows the mode: blue for cool, orange for heat, teal for dry, and so on. It goes grey when the AC is off.
- **A home screen that answers the obvious question:** what's the room at, and what is the AC doing right now.
- **Routines as simple cards.** The time, the days, what it does ("Turn on · Cool · 19° · High fan"), and an on/off switch right there. The switch still goes through the full backup-check-send-verify routine; it just doesn't make you click through a confirmation for something that small.
- **Editors** for name, time, days (with every day / weekdays / weekends / once shortcuts) and the AC settings.
- **Save a schedule as a scene** you can run with a tap.
- **Rename your AC.** The new name shows up in the Philips app too.
- **Dark mode.**
- **It opens instantly.** It shows the last known values and the last saved copy of the routines straight away, clearly marked with when they're from, then refreshes in the background.

While building it I found a nasty bug too. Every failed refresh saved a partial copy of the routines, and the app keeps only the newest dozen copies. So a dozen failed refreshes in a row, on bad wifi for instance, could push the last good copy out entirely. Fixed now, with a test.

## What it can't do (yet)

Being honest about the gaps:

- **Gear control.** My model's schema doesn't include it. Models that do have it get a control under More settings.
- **Energy and statistics.** The numbers my AC reports don't look like real measurements, so I don't draw charts from them.
- **Fahrenheit** now works the way the official panel does it (its own conversion table), but my unit runs in Celsius, so I haven't tested °F on real hardware.
- **Schedules still run in the Coolhome cloud**, not on the phone. If their cloud goes down, so do the schedules. There's no local automation engine.
- **Not every control has been tried on the real AC.** Power, temperature and the schedules have. Eco, Sleep, Turbo, Quiet, the display light and the airflow options have so far only been tried on the simulated AC.
- The old 0.4 screens are still in the code; one of them is used for backups & diagnostics.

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

Offline tests on their own: `tools/test-core.sh`, `tools/test-model.sh`, `tools/test-automation.sh`.

Debug builds have a demo mode with a simulated AC, so the interface can be worked on without the real one. Create an empty file called `demo-mode` in the app's files folder to turn it on. Release builds don't include it.

## Where things are

- `core/`: the state engine (what counts as confirmed, what's stale, merging quick taps). Plain Java, no Android.
- `app/src/main/java/net/coolhome/companion/`: cloud clients, MQTT, sessions, the routine safety steps.
- `app/src/main/java/net/coolhome/companion/ui/`: the 0.5 interface.
- `docs/`: protocol notes, state engine, automation safety, the original APK comparison and [the 0.4 technical notes](docs/0.4-technical-notes.md).

## Notes

- Personal project. Not affiliated with Philips, Elboni or Quectel.
- The client config, my account data, backups, the original APKs and the decompiled code are not in this repo.
- Some icons in `res/drawable*` come from the official Coolhome app; they belong to Philips / Elboni.
