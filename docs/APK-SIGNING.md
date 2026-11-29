# Signing the Android app (APK)

Every APK is signed with the project's key, so Android knows each new version comes from the same
developer and installs it over the old one.

## Now (until December 2026)
The key file `app/ci/mangao-release.jks` and its password are in the public repository. Anyone could use
them to sign a fake app that looks like ours. They are kept only so the APK keeps updating on the phones
used for the defense (December 1, 2026).

## After the defense: a new private key (one time, about 10 minutes)
A new key means every phone must **uninstall the app once** and install the new APK (Android refuses
an update signed with a different key). Do it before the station starts using the system.

1. On a laptop with Java installed, make the key (choose your own password, at least 6 characters, and
   keep it somewhere safe; do not put it in the repository or in a chat):
   ```
   keytool -genkeypair -v -keystore mangao-2027.jks -alias mangao -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Turn the key file into text: Windows PowerShell
   `[Convert]::ToBase64String([IO.File]::ReadAllBytes("mangao-2027.jks")) | Set-Clipboard`
   (Mac/Linux: `base64 -w0 mangao-2027.jks`).
3. GitHub > the repository > Settings > Secrets and variables > Actions > New repository secret:
   - `APK_KEYSTORE_B64`: the text from step 2
   - `APK_KEY_PASSWORD`: the password from step 1
   - `APK_KEY_ALIAS`: `mangao`
4. Delete `app/ci/mangao-release.jks` from the repository and push. The next "App build" shows
   "signing: key from GitHub secrets" in build-report.txt.
5. Keep `mangao-2027.jks` and the password in two safe places (for example the owner's laptop and a USB
   drive). Losing them means everyone has to reinstall again.

## The install warning
A signed APK still shows Android's "Install unknown apps" step and may show a Google Play Protect
notice, because it does not come from the Play Store. Ways to remove the warning:
- **Google Play, internal testing** (one-time USD 25 developer account): up to 100 testers by email
  install from the Play Store with no warning and get updates automatically. Needs a privacy policy page
  (the app uses location and the camera).
- **Android developer verification** (free "limited distribution" account for students, up to 20
  devices): registers the app and its key under a verified developer. Google will require it for apps
  installed outside the Play Store worldwide in 2027 (from September 30, 2026 in Indonesia, Singapore and
  Thailand).
