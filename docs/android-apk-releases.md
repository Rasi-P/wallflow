# WALLFLOW Android APK releases

WALLFLOW 1.7.0 starts at Android version code 10. Release APKs use the application ID `com.wallflow.capture`. Updates are optional. Settings → Android app updates shows the installed and latest versions, status, and a manual check. When an available update is dismissed, WALLFLOW waits three days to offer that version again. A different version or a manual check can show it earlier.

The APK contains the same React workspace served locally by the Android WebView. The updater runs in Kotlin, outside the WebView. The website continues to ship separately through Vercel.

## Set up permanent signing once

Use JDK 17 and the Android SDK with API 36 and Build Tools 36 (or your installed Android Build Tools). Install the repository’s Node dependencies with `npm ci`.

Before generating the key, confirm that you have a trusted workstation, an encrypted offline backup location separate from the workstation, and a password manager entry you can recover independently of that backup. The keystore and password are both required for future releases. Use the same key for every public release.

After confirming the backup plan, run this once on the trusted workstation. `keytool` prompts for a strong, unique password. The command refuses to replace an existing keystore.

```sh
(
  set -eu
  umask 077
  directory="$HOME/.wallflow-signing"
  keystore="$directory/wallflow-release.p12"
  mkdir -p -m 700 "$directory"
  if [ -e "$keystore" ] || [ -L "$keystore" ]; then
    printf '%s\n' 'Release keystore already exists. Use the existing key or restore its backup.' >&2
    exit 1
  fi
  keytool -genkeypair -storetype PKCS12 -keystore "$keystore" \
    -alias wallflow-release -keyalg RSA -keysize 3072 -validity 10000 \
    -dname 'CN=WALLFLOW Android Release'
  chmod 600 "$keystore"
  keytool -list -v -storetype PKCS12 -keystore "$keystore" -alias wallflow-release
)
```

Copy the keystore to the encrypted offline backup. Store its password in the password manager and record the alias and public certificate fingerprint in the recovery entry. Recover a copy from the backup to a separate private location. Run `keytool -list -v -storetype PKCS12 -keystore /absolute/path/to/recovered/wallflow-release.p12 -alias wallflow-release` and compare its SHA-256 certificate fingerprint with the original.

Create `native/android/release-signing.sha256` with that public fingerprint on one line, with or without colons. Keep this public fingerprint with the project source so every release builder uses the same identity. Preserve it when moving or restoring the keystore.

Provide the following settings as environment variables injected from your secret store or as private properties in your Gradle user home (usually `~/.gradle/gradle.properties`). For a local properties file, restrict access to your user with `chmod 600 ~/.gradle/gradle.properties`. Enter the absolute keystore path and the same password for both PKCS12 password settings. Keep the credentials out of command arguments, shell history, logs, and Git.

| Setting | Value |
| --- | --- |
| `WALLFLOW_RELEASE_KEYSTORE` | Absolute path of the permanent keystore |
| `WALLFLOW_RELEASE_STORE_PASSWORD` | Keystore password |
| `WALLFLOW_RELEASE_KEY_ALIAS` | `wallflow-release` |
| `WALLFLOW_RELEASE_KEY_PASSWORD` | Key password |
| `WALLFLOW_UPDATE_CERT_SHA256` | Optional release comparison value. If supplied, it must match the public pin file. For isolated debug updates, this remains the debug updater pin |
| `WALLFLOW_SUPABASE_URL` | Existing WALLFLOW Supabase URL |
| `WALLFLOW_SUPABASE_PUBLISHABLE_KEY` | Existing client publishable key |
| `WALLFLOW_WEB_HOST` | `wallflow-chi.vercel.app`, or the intended App Links host |
| `WALLFLOW_UPDATE_MANIFEST_URL` | Optional public HTTPS feed override, fixed when building the APK |

From the repository root, validate the working keystore and then the copy recovered from backup. This task unlocks the signing key and compares its certificate to the updater pin without building an APK. Unmount the backup and remove the temporary recovered copy from your private working location after confirmation.

```sh
(cd native/android && ./gradlew --no-daemon --no-configuration-cache :app:validateWallflowRelease)
(cd native/android && ./gradlew --no-daemon --no-configuration-cache :app:validateWallflowRelease \
  -PWALLFLOW_RELEASE_KEYSTORE=/absolute/path/to/recovered/wallflow-release.p12)
```

Release builds use the recorded fingerprint as the updater pin. Release assembly fails if the pin or credentials are missing, the key cannot be unlocked, its certificate differs from the pin, or the Android debug signing certificate is supplied. A normal debug build still uses the existing debug signing configuration with update checks disabled. For isolated debug updates, provide a test feed and the certificate that actually signs the test APK. Use a separate test package.

## Configure public hosting and App Links

The default release feed is [the WALLFLOW GitHub latest-release asset](https://github.com/Rasi-P/wallflow/releases/latest/download/wallflow-android-update.json). The release and its assets must be publicly readable without a GitHub account. If the source repository is private, publish the APK and manifest in a public distribution repository that you control, and set `WALLFLOW_UPDATE_MANIFEST_URL` to its stable feed URL before signing the first APK. GitHub resolves the stable feed to the latest non-draft, non-prerelease release. Set the APK URL in the feed to the explicit release tag so an older cached manifest still points to its original APK. If hosting elsewhere, serve the APK from the same host as the feed or use a GitHub Release asset. Redirects are restricted to HTTPS on the configured feed host or GitHub release asset origins. Custom HTTPS ports are accepted only when configured for the feed origin. [GitHub release asset links](https://docs.github.com/en/repositories/releasing-projects-on-github/linking-to-releases)

The checked-in [Android association](../public/.well-known/assetlinks.json) contains the permanent release and existing debug fingerprints for `com.wallflow.capture`. Vite copies it to `dist/.well-known/assetlinks.json` by default. [Vercel routing](../vercel.json) sets its JSON content type, and the application rewrites apply to the named app and callback routes. Android must be able to fetch the association anonymously over HTTPS with HTTP 200, JSON content type, and no redirect. [Android website associations](https://developer.android.com/training/app-links/configure-assetlinks)

1. In Vercel, select the existing project whose **Domains** includes `wallflow-chi.vercel.app`. Check **Settings → Environments → Production → Branch Tracking** for the configured production branch. The repository's build command is `npm run build` and its output directory is `dist`.
2. Check the project's Production environment variables. Leave both `WALLFLOW_ANDROID_APPLICATION_ID` and `WALLFLOW_ANDROID_SHA256_FINGERPRINTS` unset to use the checked-in file. If the project uses both overrides, set the ID to `com.wallflow.capture` and the fingerprint list to both values from the checked-in file, separated by a comma.
3. Before deploying, run `npm run build` from the reviewed source and confirm `dist/.well-known/assetlinks.json` contains both fingerprints. If there are no overrides, run `cmp public/.well-known/assetlinks.json dist/.well-known/assetlinks.json` for an exact comparison.
4. After deployment approval, use the existing production Git integration to deploy the reviewed revision containing the association. If the automatic deployment needs to be started manually, open **Deployments → … → Create Deployment**, enter the reviewed revision on the configured Production branch, and select **Create Deployment**. In the resulting deployment details, confirm **Production**, **Ready**, the intended revision, and the production domain. [Vercel Git deployments](https://vercel.com/docs/git)

After deployment, run this from the repository root. It fetches the file without following redirects and checks the HTTP status, media type, and full association.

```sh
assetlinks_check_dir="$(mktemp -d)"
curl --fail --show-error --silent --proto '=https' \
  --output "$assetlinks_check_dir/assetlinks.json" \
  --write-out '%{http_code}\n%{content_type}\n' \
  https://wallflow-chi.vercel.app/.well-known/assetlinks.json > "$assetlinks_check_dir/response"
node --input-type=module - "$assetlinks_check_dir" <<'NODE'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const directory = process.argv[2]
const [status, type] = readFileSync(`${directory}/response`, 'utf8').split('\n')
assert.equal(status, '200')
assert.equal(type?.split(';')[0].trim().toLowerCase(), 'application/json')
const read = (file) => JSON.parse(readFileSync(file, 'utf8'))
assert.deepEqual(read(`${directory}/assetlinks.json`), read('public/.well-known/assetlinks.json'))
console.log('Production Android App Links association matches the release.')
NODE
```

Verify the domain on a clean Android 12 or newer test device with the permanently signed APK installed.

```sh
# Set WALLFLOW_TEST_DEVICE to the serial of the clean device listed by adb devices.
adb -s "$WALLFLOW_TEST_DEVICE" shell pm verify-app-links --re-verify com.wallflow.capture
adb -s "$WALLFLOW_TEST_DEVICE" shell pm get-app-links com.wallflow.capture
```

Wait for `wallflow-chi.vercel.app` to report `verified` before testing sign-in and Quick Capture links on that device. The Android manifest limits the verified links to `/capture/native/android` and `/auth/native/android/callback`.

## Verify Google sign-in for the release

WALLFLOW 1.7 opens Google in the external browser through Supabase OAuth with PKCE. Supabase redirects the completed flow to the Android callback, where Kotlin exchanges the code and stores the session. The bundled workspace obtains the current access token from the origin-restricted native bridge. This flow uses the existing Google Web application client. An Android OAuth client registered with SHA-1 is required for native Credential Manager sign-in if that feature is introduced. The App Links association uses SHA-256. [Supabase Google provider](https://supabase.com/docs/guides/auth/social-sign-in/auth-google) · [Google native Android integration](https://codelabs.developers.google.com/sign-in-with-google-android)

1. In Supabase project `cxxpjrkzlhjaqxalkyct`, open **Authentication → Sign In / Providers → Google** and identify the current client ID. In **Authentication → URL Configuration**, confirm the exact redirect URLs `https://wallflow-chi.vercel.app/auth/native/android/callback` and `https://wallflow-chi.vercel.app/auth/callback`. Retain the existing redirects.
2. In **Google Cloud Console → Google Auth Platform → Clients**, open the existing **Web application** with that client ID. Confirm its authorized redirect URIs include `https://cxxpjrkzlhjaqxalkyct.supabase.co/auth/v1/callback`. The two Vercel redirects belong in Supabase. Retain the existing Web application client and secret.
3. On a clean device after App Links verification, complete Google sign-in with an authorized test account. Verify that the browser returns to WALLFLOW, the WebView opens the correct workspace, and reopening the app retains the session. Confirm the website Google sign-in and Quick Capture paths as well.

For a future Credential Manager integration, use **Google Auth Platform → Clients → Create client → Android**, package `com.wallflow.capture`, and release SHA-1 `97:13:63:ED:9F:68:78:A9:6B:91:7A:72:4C:B4:82:3F:88:6A:72:38`. WALLFLOW 1.7's browser flow continues to use the existing Web client.

## Build and publish the first release

Run from the repository root. Use release code 10 for the first release and strictly increase it for each subsequent release. Bump it in the build configuration or pass the version properties consistently when building.

```sh
(cd native/android && ./gradlew --no-daemon --no-configuration-cache :app:assembleRelease \
  -PWALLFLOW_ANDROID_VERSION_NAME=1.7.0 -PWALLFLOW_ANDROID_VERSION_CODE=10)

apk=native/android/app/build/outputs/apk/release/app-release.apk
tools="$ANDROID_HOME/build-tools/36.0.0"
"$tools/apksigner" verify --print-certs "$apk"
shasum -a 256 "$apk"
```

Compare the APK certificate with the recorded fingerprint. Create a **draft** GitHub Release tagged `android-v1.7.0`. Upload the signed APK as `wallflow-1.7.0.apk`. Then generate the manifest using that exact asset name. Replace the repository owner and name in the example if you chose a dedicated public distribution repository.

```sh
python3 scripts/android-update-manifest.py \
  --apk "$apk" --build-tools "$tools" \
  --certificate "$(cat native/android/release-signing.sha256)" --minimum-code 10 \
  --apk-url "https://github.com/Rasi-P/wallflow/releases/download/android-v1.7.0/wallflow-1.7.0.apk" \
  --note "Check for verified WALLFLOW updates from WALLFLOW Settings." \
  > wallflow-android-update.json
```

Upload `wallflow-android-update.json` to the same draft release. Review the APK and manifest versions and published notes. Publish the release as the latest Android release after it passes the device checks below. Keep APK assets immutable at each published tag. For a bad release, stop offering it and follow with a fixed build with a higher code. Never offer a downgrade from this updater. If separate projects publish unrelated stable releases from the same repository, use a dedicated public distribution repository or separately maintained stable feed URL before the first release.

Check both URLs without credentials and verify the downloaded bytes before distributing the link.

```sh
curl --fail --location --proto '=https' --proto-redir '=https' \
  https://github.com/Rasi-P/wallflow/releases/latest/download/wallflow-android-update.json
curl --fail --location --proto '=https' --proto-redir '=https' \
  https://github.com/Rasi-P/wallflow/releases/download/android-v1.7.0/wallflow-1.7.0.apk \
  --output /tmp/wallflow-release-verification.apk
shasum -a 256 /tmp/wallflow-release-verification.apk
"$tools/apksigner" verify --print-certs /tmp/wallflow-release-verification.apk
```

The JSON fields are `appId`, `latestVersion`, `versionCode`, `minimumSupportedVersionCode`, `apkUrl`, `sha256`, `fileSize` (bytes), `releaseNotes` (plain-text strings), and `publishedAt` (UTC ISO 8601). The app uses `versionCode` for ordering. The minimum is informational. The app never forces an update. The generator extracts the version and package from the APK, validates the signing certificate, and generates the checksum and byte count.

A first-time user downloads the APK directly from the release page, opens it, permits installation by that browser or file manager when Android asks, and confirms installation. After the initial release, subsequent updates are available inside WALLFLOW. Monitor regional Android developer verification requirements for direct distribution. [Android Developer Console requirements](https://developer.android.com/developer-verification/guides/faq)

## One-time migration from debug version 1.6

The installed debug version 1.6 (code 9) and the public release have different signing certificates. Android cannot replace the debug app with the release APK under the same application ID. The updater also rejects a key mismatch. Keep the current debug installation and its data until all recovery checks are complete. WALLFLOW does not export Android Keystore keys or automatically carry debug-only session data, preferences, widget placement, or pending encrypted outbox data into a differently signed installation.

1. Open the debug app with network access and sign in to the original account. Finish any active editing. Use the workspace sync and Quick Capture outbox to complete pending operations. Resolve failures or conflicts and verify the queue is empty. Keep the debug installation intact if any operations cannot be recovered.
2. Confirm the latest notes, boards, and sections on the website with the same Google account. Export the account workspace backup from the debug Android app and store it securely. For any device-local browser board, back it up separately. Record any device-only settings you want to restore. Treat these files as private.
3. Verify the release APK and Google callback flow on a clean test device first. Install the public release on a clean device and sign in to the same account to confirm synced data is present. Any eventual replacement on the original device needs a separate, informed decision by the owner after recovery is verified. An in-place certificate migration preserving the debug sandbox is unavailable.
4. Future release-to-release updates signed with the permanent key are normal Android package replacements. The app uses the same package and storage paths. Android retains the application sandbox and Keystore namespace. Before staging an install, WALLFLOW asks the existing workspace outbox to persist the current draft. Session validity still depends on the existing account flow.

## Device checks and troubleshooting

- Use a test account and two consecutive versions signed by the same key. Confirm check, Later, manual check, progress, download cancel, verification, Android permission flow, and installer cancellation before accepting installation. Verify account state, an offline edit, pending Quick Capture, preferences, widget and reminders afterward.
- Recheck offline or interrupted downloads. Retry starts a clean download. Confirm a corrupted payload, other package, mismatched version or other certificate is rejected before Android installation.
- If Android blocks installs, open **Allow from this source** for WALLFLOW, return to the app, and tap **Continue to Install**. Managed-device policy or manufacturer security controls may still prohibit it. There is no silent installer. No notification permission is needed for the in-app prompt.
- If downloads fail for storage, free space and retry. The app needs room for the private download and Android’s staged copy. If release discovery fails, check for public HTTPS access and that the intended release is marked latest.
- If login returns to the browser, check the installed certificate against the public App Links association and verify the unchanged OAuth callback route. Updating does not change or repair hosted auth configuration.
