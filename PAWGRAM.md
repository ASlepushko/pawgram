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

The standalone module includes the Firebase Android configuration for this package in the ChatQQ project. Push delivery must be tested separately with a signed-in client. The native Telegram data-center connections use a loopback adapter that forwards SOCKS5 over pinned TLS to the RU VPS on port 19443. The RU VPS forwards TLS over WireGuard to the Kazakhstan listener, which connects only to allowed Telegram IP ranges and ports. Pawgram prompts for an individually issued relay key before sign-in. Replace the key via Settings → Data and Storage → Pawgram relay. The relay key is stored in the app’s private no-backup directory. It is separate from the Telegram sign-in code and the legacy gateway account token. Android push and external web content follow their respective network stacks.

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
