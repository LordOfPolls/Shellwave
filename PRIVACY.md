# Privacy Policy for Shellwave

**Last updated:** 26 December 2026

Shellwave ("the app") is an SSH client for Android. This policy explains what
data the app handles and, just as importantly, what it does not.

## Summary

The developer doesn't collect any of your data.
Shellwave has no analytics, no crash reporting, no advertising, no account system and no backend server.
What you enter stays on your device unless you send it to a server you chose, or export or share it.
Saved credentials are encrypted. Most other data isn't, see below.
The Google Play build also includes Google Play Billing and Google Play In-App Review.

## Data the app stores

All of it is stored on your device, in the app's private storage.

**Encrypted**, with a key held in the Android Keystore:

- Passwords, private keys and key passphrases you save.
  You can also require your biometrics to unlock them.

**Not encrypted by Shellwave**, so plain rows and files that rely on Android's app sandbox:

- Hosts: names, addresses, ports, usernames, MAC addresses, port forwards and per-host settings,
  plus when you last connected to each one and how many times.
- Public keys and certificates.
- Scripts.
- Stored script output: what each script run printed, kept until you delete the script.
  Values of secret script parameters are redacted first.
  Anything else a command prints is stored as it is.
- Known host keys.
- A temporary copy of a remote file you open with another app, in the app's cache.
- App preferences, including the automation token if you let other apps run scripts.
- A count of successful connections and script runs, and when you were last asked.
  It's used to decide when to offer the optional supporter purchase, once.
  The Google Play build also uses it to decide when to ask for a review.

Cloud backup is off, and Android's device-to-device transfer skips the database.
That transfer can still copy preferences and known host keys to a new device.

Biometric checks are done by Android.
Shellwave only learns whether you passed, and never sees your fingerprint or face.

## Data the app transmits

- **SSH and SFTP** to the hosts you configure, including jump hosts and port forwards.
  Traffic goes from your device to your server, never through the developer.
- **Reachability checks**, if you turn them on (they're off by default).
  While the app is in the foreground, it opens a TCP connection to each saved host that has no jump host, then closes it.
  Nothing is sent over it. Metered networks are skipped unless you allow them.
- **Wake-on-LAN**, when you ask for it: a UDP broadcast on your local network containing the host's MAC address.
- **Links** you choose to open go to your browser or another app.
- **Google Play Billing**, in the Google Play build only.
  It talks to Google to look up and make the supporter purchase, when the app starts and when you buy.
  Google's library may send Google its own diagnostic data.
  [Google's privacy policy](https://policies.google.com/privacy) covers that.
  The `foss` build (F-Droid and GitHub) doesn't contain it.
- **Google Play In-App Review**, in the Google Play build only.
  It talks to the Play Store app on your device to show the review card.
  Whatever you submit goes to Google, and Shellwave isn't told whether you left a review.
  The `foss` build doesn't contain it.

## Data you choose to export

A config export contains your hosts, scripts and settings, including public keys and when you last connected to each host.
It contains no passwords, private keys or script output.
It isn't encrypted, so check your scripts for anything secret before you share it.
Session logs and downloaded files go wherever you choose to save them.
Shellwave doesn't upload any of these on its own.

## Third parties

Shellwave has no third-party analytics, advertising or tracking SDKs, and doesn't sell your data.
The third-party services are Google Play Billing and Google Play In-App Review, both described above.

## Permissions

- **Internet and local network access**: SSH connections, reachability checks and Wake-on-LAN.
- **Network state**: to tell whether the network is metered before a reachability check.
- **Biometrics** (`USE_BIOMETRIC`, `USE_FINGERPRINT`): to unlock credentials you protected that way.
- **Foreground service**: to keep sessions and script runs going in the background.
- **Notifications**: session status and script results.
- **Vibrate**: haptic feedback, such as the terminal bell.
- **Wake lock and run at startup**: added by Android's WorkManager library, which the home screen widgets use.
- **Billing**, in the Google Play build only: the supporter purchase.

## Data deletion

Uninstalling Shellwave, or clearing its data in Android settings, removes everything the app stores.
Deleting a host also removes its saved password, unless another host uses it.
SSH keys stay until you delete them on the Keys screen.
Passwords you replaced in version 1.12.0 or earlier can remain on your device until you clear the app's data.
Files you exported or downloaded stay where you put them.

## Children's privacy

Shellwave is not directed at children, and the developer collects no data from anyone, including children.

## Changes to this policy

If this policy changes, the "Last updated" date above will be revised and
the new version published at the same location.

## Contact

Questions about this policy can be raised via
[GitHub Issues](https://github.com/LordOfPolls/Shellwave/issues) or by
emailing dev@lordofpolls.com
