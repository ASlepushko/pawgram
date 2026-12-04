# Pawgram Android fork

The standalone build targets arm64 Android devices and uses the Android package `dev.pawgram.telegram`. The built-in themes and chat wallpapers use Telegram's defaults. The launcher uses the original Nox paper plane with paw prints on its backdrop.

Build with Android SDK 36, NDK 27.2.12479018, NDK 28.2.13676358 (Media3), and CMake 3.22.1. Initialize the repository submodules first. From this checkout:

```bash
export PAWGRAM_TELEGRAM_API_ID="$(< "$HOME/tokens/app_id")"
export PAWGRAM_TELEGRAM_API_HASH="$(< "$HOME/tokens/app_key")"
./gradlew :TMessagesProj_AppStandalone:assembleAfatDebug -PpawgramStandalone
export PAWGRAM_RELEASE_KEYSTORE="$HOME/keystores/pawgram/pawgram.p12"
export PAWGRAM_RELEASE_STORE_PASSWORD="$(< "$HOME/keystores/pawgram/passphrase")"
./gradlew :TMessagesProj_AppStandalone:assembleAfatStandalone -PpawgramStandalone
unset PAWGRAM_TELEGRAM_API_ID PAWGRAM_TELEGRAM_API_HASH PAWGRAM_RELEASE_KEYSTORE PAWGRAM_RELEASE_STORE_PASSWORD
```

Debug uses the local Android debug key. Standalone release is unsigned without the private Pawgram PKCS12 keystore and passphrase.

The standalone module includes the Firebase Android configuration for this package in the ChatQQ project. Push delivery must be tested separately with a signed-in client. The native Telegram data-center connections use a loopback adapter that forwards SOCKS5 over pinned TLS to the RU VPS on port 19443. The RU VPS forwards TLS over WireGuard to the Kazakhstan listener, which connects only to allowed Telegram IP ranges and ports. New installations request approval after the user confirms their phone number. The Android app creates its own relay credential and stores it in the private no-backup directory. The enrollment server receives the phone number and a credential digest. Telegram verification codes and passwords stay in the Telegram login flow. Existing manually issued credentials continue to work. A signed-in installation without a relay credential can submit an approval request for the current account without signing out. Android push and external web content follow their respective network stacks.

## Upstream updates

Keep the fork on the local `main-paw` branch. Fetch Telegram's upstream changes with `git fetch origin`, then merge `origin/master` into `main-paw`. Build and test the standalone Android variant after resolving any conflicts. The APK signing key and Telegram credentials live outside this checkout.

## Roll out the new relay keys

Run key management in a private terminal as the relay service user. The registry and its parent directory must be writable only by that account. The issuance command prints the key once. Deliver it privately to its recipient.

```bash
python3 pawgram/native-route/manage_keys.py /path/to/route.keys issue first-device
python3 pawgram/native-route/manage_keys.py /path/to/route.keys revoke first-device
```

Set `PAWGRAM_ROUTE_KEYS` to the absolute registry path in the relay service environment. Deploy the new server and restart the service after issuing keys and preparing the new APKs. This removes support for the shared key in older APKs. The relay closes revoked connections within about five seconds and permits up to 12 concurrent connections per key. Keep the legacy web gateway token and Telegram session entirely separate.

The static landing page is in `pawgram/site/telegram/`. Install the directory under `/var/www/pawgram/` and include `pawgram/site/telegram.nginx.conf` in the existing HTTPS virtual host.


## Phone approval service

Run `pawgram/native-route/enrollment.py` with the supplied systemd unit. Install it at `/usr/local/lib/pawgram/enrollment.py`. Set `PAWGRAM_ENROLLMENT_DB=/var/lib/pawgram-enrollment/requests.sqlite` in the relay service environment so it can check approved digests alongside the manual registry.

Set up a private nginx Basic Auth credential for `/telegram/admin` at `/etc/nginx/pawgram-approvals.htpasswd`. Include `pawgram/site/pawgram-enrollment.nginx.conf` in the nginx HTTP context and the landing snippet in the existing HTTPS virtual host. The enrollment service only listens on loopback. Keep the systemd database directory private.

On the admin page, approve or decline pending device requests. Approving grants relay use to the requesting device. Telegram independently verifies the number during sign-in. Revoking removes the phone number from the queue and closes the device’s active relay connections within about five seconds.

To manage an existing manual credential in the admin panel, import its registry entry with a device label:

```bash
python3 pawgram/native-route/import_manual_key.py /path/to/route.keys /var/lib/pawgram-enrollment/requests.sqlite owner-phone "Pixel 10 Pro Fold"
```

The device keeps using the same credential. Once imported, the legacy registry entry is removed so revoking the approval disables that credential.

## Android updates

Pawgram release builds check `/telegram/update/android.json` on launch. When the feed advertises a newer build, the app verifies the downloaded APK size and SHA-256, its package and version, and whether its signature matches the installed app. Installation goes through the Android installer.

Publish the signed release APK under the versioned download route first. Generate the feed with `pawgram/site/android_update_manifest.py` using SDK `aapt` and `apksigner`, then replace the server's `android.json` atomically. Keep the release signing key consistent across updates. Debug APKs use a separate signing key and remain manual downloads.
