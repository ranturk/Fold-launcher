# Fold Launcher

A custom Android home screen for the Galaxy Z Fold 8, built around its two screens.

## Install

1. On your phone, open this repo's **Releases** page and download the newest `app-release.apk`.
2. Open the file, and allow your browser to install apps when Android asks. Play Protect may warn you because the app isn't from the Play Store. Tap **Install anyway**.
3. Press the home button and pick **Fold Launcher**, or go to Settings › Apps › Default apps › Home app.

New builds install over the old one and keep your layout. The launcher tells you when a new build is out.

## Using it

- **Swipe up:** opens the tray (two rows of favorite apps). Swipe up again for the full app drawer.
- **Swipe down:** opens notifications.
- **Swipe right from the first home page:** opens the scrolling widget screen.
- **Long-press empty space:** add widgets, apps or pages, see hidden apps, or open settings.
- **Long-press an app, folder or widget:** shortcuts, move, resize, make a folder, remove, uninstall.
- **Double-tap empty space:** locks the screen. The first time, turn on Fold Launcher under Accessibility.
- The cover and inner screens each have their own layout.

## Builds

Every push to `main` builds an APK with GitHub Actions and publishes it as a release. Builds are signed with a key stored in the repo's Actions secrets (`SIGNING_KEYSTORE`, `SIGNING_PASSWORD`), so updates install over each other.
