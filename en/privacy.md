# Xinghe Door Privacy Notice

Last Updated: December 28, 2026

This notice explains how eternityTian, the developer of Xinghe Door, handles personal data in the RApp running inside the RayNeo app and in the optional Xinghe Assistant app for Android. Both apps support only the China region of TTLock. No separate Xinghe account is required. The developer does not operate a server that receives unlock requests.

---

## 1. Personal Data We Collect and Use

- **Sign-in and lock selection.** On your phone, you enter your TTLock phone number or email address, **login password, China developer app ID and app secret**, and lock alias. Xinghe Door sends your account identifier, a password digest and app credentials to TTLock over HTTPS. It uses the resulting **access token** to look up electronic keys by alias and check lock and key identifiers, status, permissions and validity. Never enter a door keypad code.
- **Bluetooth pairing and unlocking.** Xinghe Assistant generates a 12-digit pairing code. The apps communicate over an authenticated, encrypted connection on the same phone. A rehearsal sends target and validity information without passing a Bluetooth key to the assistant or connecting to the lock. Enabling live standby requires Android authentication. The assistant receives only the authentication result. For a live request, it receives the **Bluetooth address and electronic key** to operate the selected lock.
- **Remote unlocking.** Xinghe Door checks permissions with TTLock directly. The connectivity test reads battery level only. An unlock request sends the access token, app ID, lock ID and timestamp to TTLock and receives its response. This path bypasses Xinghe Assistant.
- **Voice and automatic activation.** In voice mode, RayNeo accesses the glasses microphone for up to 15 seconds per attempt. Press the dial briefly to cancel. RayNeo's recognition service may process **voice audio** online. Xinghe Door matches the final text without saving audio or transcripts. Once you explicitly enable unlocking on launch on your phone, opening the glasses app can send a request without microphone use. Both modes can work while your phone is locked.
- **Background operation.** The assistant uses Nearby Devices permission to scan for and connect to your lock and network permission to communicate with the RApp on the same phone. A foreground service, wake locks, notifications and vibration support standby and alerts. Lock-screen notifications may reveal operation status. With restart recovery enabled on Android 13 or later, the assistant attempts to resume live standby after the first phone unlock following a restart.

---

## 2. Data Retention and Security

- **Sign-in forms.** Starting with version 1.0.2+19, both the Bluetooth and remote sign-in forms on your phone show your phone number or email address in plain text and mask your password and app secret. If the app detects a formatting error on your phone before submission, it keeps your entries so you can correct them. Unsubmitted drafts stay in memory only, for up to two minutes each time the app goes into the background. Cancelling or leaving the form clears the fields.
- **Correcting a rejected sign-in.** The app clears the form when it sends a sign-in request. Only if the TTLock server explicitly rejects the sign-in does the app restore all your entries so you can edit them. The restored entries stay in memory only in the current form on your phone **for up to two minutes from the time of rejection**. The app clears them immediately if it goes into the background, you leave the page or you manually clear the form. A successful sign-in leaves the fields empty.
- **Earlier versions.** In versions before 1.0.2+19, entries stay in memory only, for up to two minutes each time the app goes into the background. Submitting, cancelling or leaving the form clears the fields. A rejected sign-in does not restore them.
- **Verification results and credentials.** Unsaved verification results last up to 90 seconds. Xinghe Door does not persist your password, app secret or refresh token.
- If you choose to save access, the RApp separately encrypts Bluetooth and remote credentials, including the access token, app ID, target identifiers, alias and expiry. Bluetooth storage also includes the lock address and electronic key. **The Bluetooth cache is usable for up to 24 hours**, subject to token and grant expiry. Offline revocation checks can be delayed. Expired data may remain on disk until cleared.
- Encryption keys and ciphertext share the RayNeo app sandbox. **Compromise of the sandbox or runtime may expose access to other locks on your account.** Some HTTPS query URLs contain tokens. Disable debugging, traffic capture and screen sharing before signing in or operating a lock.
- The trigger mode and custom phrase are ordinary local settings. Never use a password as a phrase. Request times, recent remote success and pending status help prevent duplicate submissions.
- Pairing codes expire after 90 seconds. Locking the phone cancels pending pairing. Copying a code places it on the system clipboard, where automatic removal may fail. Both apps retain pairing information. The assistant protects pairing keys with Android Keystore. It handles each electronic key in memory and does not persist TTLock login credentials or electronic keys. It keeps the rehearsed target digest, address suffix, authorization expiry, standby preferences and up to 50 recent local events, including time, screen lock status and result.

---

## 3. Sharing with Third Parties

RayNeo provides the RApp runtime, glasses interaction, microphone access, speech recognition, storage and networking. TTLock's China service (cnapi.ttlock.com) handles sign-in, key lookup, connectivity checks and remote unlocking. Xinghe Assistant uses TTLock Android SDK 3.5.7 to process the lock address, key and Bluetooth result. Android handles system authentication, pairing key protection and notifications. Xinghe Door uses @noble/ciphers 2.1.1 locally for encryption and communication with the assistant.

The apps do not include a feature that uploads your credentials, recordings, keys or operation history to the developer or sells or publishes those data.

---

## 4. International Data Transfers

The apps keep local settings and saved grants on your phone. The China region identifies the TTLock endpoint used. For processing locations, retention and international transfers by RayNeo, its speech service, TTLock or Android services, consult the respective providers' privacy notices.

---

## 5. Your Privacy Rights

You can review the selected lock and assistant history, sign in again to correct the target, and revoke system permissions. Saving a voice phrase switches off unlocking on launch. To stop using the service, follow these steps.

1. Stop standby in Xinghe Assistant. This blocks future Bluetooth requests only. It cannot recall a submitted request or stop remote unlocking.
2. Clear the local Bluetooth key and remote authorization separately on their respective Xinghe Door pages. Switching methods leaves saved grants in place.
3. Unpair in both apps. Clear Xinghe Assistant's app data to remove its local settings and history.
4. Local deletion leaves cloud permissions active. If your phone is lost or access may be compromised, promptly revoke access through TTLock or the key issuer. Contact TTLock for changes to or deletion of a TTLock account.

Contact the developer to request access, correction, supplementation, a copy or deletion of data, to withdraw consent, or to ask about processing. The developer cannot read or erase data on your device remotely.

---

## 6. Children's Privacy

The service is for authorized lock users and is not intended for children under 14. Minors should use it with a guardian's knowledge and guidance. If a child has used the service without authorization, stop standby, revoke access and contact the developer.

---

## 7. Changes to This Notice

The notice may change as the service evolves. Review the update date and current text for changes to data handling practices.

---

## 8. Contact Us

Email eternityTian at [ettiancoder@gmail.com](mailto:ettiancoder@gmail.com) for privacy questions, complaints, requests about your data or security concerns. You can also use [GitHub Issues](https://github.com/eternityTian/xinghe-door/issues) for general feedback. Issues are public. Never send passwords, keys, tokens or pairing codes. Do not publish account details, lock addresses, activity logs or screenshots containing personal information.
