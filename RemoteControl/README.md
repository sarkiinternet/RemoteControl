# Remote Control

Minimal Android app (Kotlin, single module) for remote-controlling your own Android devices via Firebase Realtime Database + AccessibilityService, with optional JPEG screen mirroring via MediaProjection + Firebase Storage.

**minSdk 30 · targetSdk 35 · no root · no ADB**

---

## Features

| Feature | Implementation |
|---------|----------------|
| Gestures | AccessibilityService + dispatchGesture – tap, swipe, back, home, recents |
| Text injection | ACTION_SET_TEXT on focused editable node |
| Commands | RTDB `/devices/{id}/commands` → `/results` |
| Device meta | `/devices/{id}/meta` – ANDROID_ID, model, battery, screen size, 30s heartbeat, uid |
| Screen mirror | MediaProjection → 720p JPEG q40 → Storage `/frames/{id}.jpg` @ ~2 fps |
| Roles | `ADMIN_UID` sees device list + control; other devices see status + “Start screen share” |
| Auth | Firebase Anonymous Auth |
| Security | Strict RTDB + Storage rules keyed on ADMIN_UID / device uid |

---

## Setup

### 1. Firebase

1. Create a project → add Android app `com.devicecontrol.remote`.
2. Download **google-services.json** → `app/google-services.json`.
3. Enable **Anonymous** sign-in (Authentication → Sign-in method).
4. Create **Realtime Database** (locked mode) and paste `database.rules.json`.
5. Create **Storage** and paste `storage.rules`.
6. **Important:** replace every `PASTE_ADMIN_UID_HERE` in:
   - `app/src/main/java/com/devicecontrol/remote/Constants.kt`
   - `database.rules.json`
   - `storage.rules`  
   with your admin phone’s Firebase Auth UID.

   How to get the UID:
   - Install a debug build, open the app once (signs in anonymously), then check Firebase Console → Authentication → Users, **or**
   - Temporarily log `FirebaseAuth.getInstance().currentUser?.uid` and copy it.

### 2. Build

```bash
./gradlew assembleDebug
# or open in Android Studio
```

### 3. Devices

**Controlled phone(s)**  
1. Install APK → onboarding (Accessibility + battery exemption).  
2. Status screen appears → “This device is registered”.  
3. Optionally tap **Start screen share** (MediaProjection prompt once).

**Admin phone**  
1. Same APK, but with `ADMIN_UID` matching this phone’s anonymous uid.  
2. Device list appears. Tap a device → control screen (live frame if sharing, touchpad, nav buttons, text).

---

## Data layout

```
/devices/{deviceId}/
  meta/          # written by device: uid, model, battery, online, lastSeen, screenWidth/Height, sharing
  commands/      # written by admin, status updated by device
  results/       # written by device, read by admin

Firebase Storage:
  /frames/{deviceId}.jpg   # overwritten ~2 fps by device; polled by admin
```

---

## Project layout

```
app/src/main/java/com/devicecontrol/remote/
  Constants.kt                 # ADMIN_UID
  RemoteApp.kt
  service/
    RemoteAccessibilityService.kt
    CommandService.kt          # registration + command listener
    ScreenCaptureService.kt    # MediaProjection → JPEG → Storage
    BootReceiver.kt
  ui/
    MainActivity.kt            # routes admin vs device
    DeviceStatusActivity.kt    # non-admin status + screen-share button
    ControlActivity.kt         # admin touchpad + frame poll
    OnboardingActivity.kt
  util/
    DeviceInfo.kt
    AccessibilityHelper.kt
database.rules.json
storage.rules
.github/workflows/build.yml
```

---

## Notes

- Coordinate mapping uses the device’s real `screenWidth` / `screenHeight` from meta, so taps land correctly regardless of the admin’s panel size.
- Frames are intentionally low quality (JPEG 40, max 720px) to keep Storage bandwidth and cost low.
- Only devices you own should run this app; AccessibilityService + MediaProjection can control and view the entire UI.

## Licence

MIT – use at your own risk on devices you own.
