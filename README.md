# BK Murli – Daily 4 AM Hindi Murli Reader (Android)

Every day at **4:00 AM** (changeable) the app wakes the phone, opens
https://www.bkthai.org/murli/ in a hidden browser, taps **Hindi Murli**
(the site picks today's date from the phone's clock), extracts the text and
**reads it aloud in Hindi** using the phone's Text-to-Speech voice.

## Features
- **Choose your own murli website** (or a direct MP3 link) on the main screen; default is bkthai.org Hindi
- If the website has an audio murli it is played; otherwise the text is read aloud
- Daily alarm at 4:00 AM (works in Doze / after reboot)
- ▶ Play now / ■ Stop buttons, plus Stop in the notification
- Adjustable start time and reading speed
- Murli page shown in-app for reading along
- Auto-retry (4 attempts, 30 s apart) if internet is slow at 4 AM

## Build the APK

**Option A – Android Studio (easiest)**
1. Unzip, then *File › Open* the `BKMurliApp` folder.
2. Let Gradle sync, then *Build › Build APK(s)*.
3. Copy `app/build/outputs/apk/debug/app-debug.apk` to your phone and install.

**Option B – GitHub (no software needed)**
1. Create a new GitHub repo and upload these files.
2. Open the *Actions* tab → *Build APK* runs automatically.
3. Download the **BKMurli-apk** artifact and install it on your phone.

## First-run setup on the phone
1. Allow **notifications**.
2. Allow **Alarms & reminders** (exact alarm) when asked.
3. Choose **Allow** for "ignore battery optimisation".
4. Make sure a **Hindi voice** is installed:
   Settings › Accessibility/System › Text-to-speech › Google TTS › Install voice data › हिन्दी.
5. On Xiaomi/Oppo/Vivo/Realme/Samsung: also enable **Autostart** and set battery
   to **No restrictions** for BK Murli, otherwise the phone may block the 4 AM start.
6. Tap **▶ Play now** once to test.

## Notes
- The phone's date must be correct – the website uses it to choose the murli.
- The media volume is used, so keep media volume up at night.
