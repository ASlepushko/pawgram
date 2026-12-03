# Pawgram Android fork

The standalone build targets arm64 Android devices and uses the Android package `dev.pawgram.telegram`. The built-in themes and chat wallpapers use Telegram's defaults. The launcher uses the original Nox paper plane with paw prints on its backdrop.

Build with Android SDK 36, NDK 27.2.12479018, NDK 28.2.13676358 (Media3), and CMake 3.22.1. Initialize the repository submodules first. From this checkout:

```bash
export PAWGRAM_TELEGRAM_API_ID="$(< "$HOME/tokens/app_id")"
export PAWGRAM_TELEGRAM_API_HASH="$(< "$HOME/tokens/app_key")"
export PAWGRAM_ROUTE_TOKEN="$(ssh -F ~/.ssh/config -J paws-ru kazakhstan \
  'cd "$HOME/pawgram-native-route" && . ./route.env && printf "%s" "$PAWGRAM_ROUTE_TOKEN"')"
./gradlew :TMessagesProj_AppStandalone:assembleAfatDebug -PpawgramStandalone
unset PAWGRAM_TELEGRAM_API_ID PAWGRAM_TELEGRAM_API_HASH PAWGRAM_ROUTE_TOKEN
```

The standalone module includes the Firebase Android configuration for this package in the ChatQQ project. Push delivery must be tested separately with a signed-in client. The native Telegram data-center connections use a loopback adapter that forwards SOCKS5 over pinned TLS to the RU VPS on port 19443. The RU VPS forwards TLS over WireGuard to the Kazakhstan listener, which connects only to allowed Telegram IP ranges and ports. The route token grants use of this restricted relay and is separate from the gateway account token. Android push and external web content follow their respective network stacks.

## Upstream updates

Keep the fork on the local `main-paw` branch. Fetch Telegram's upstream changes with `git fetch origin`, then merge `origin/master` into `main-paw`. Build and test the standalone Android variant after resolving any conflicts. The APK signing key and Telegram credentials live outside this checkout.
