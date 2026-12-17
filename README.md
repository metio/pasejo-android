<!--
SPDX-FileCopyrightText: The pasejo Authors
SPDX-License-Identifier: 0BSD
-->

# pasejo for Android

An Android app for stores on a [pasejo](https://github.com/metio/pasejo) server and for the store files of the pasejo CLI. For a server, it signs in through the system browser, at the server's identity provider or with a passkey on the server's own page, and enrolls the phone as a device that an admin approves; the set-up refuses a server that offers neither. A store file needs no server: the CLI adds the phone's age recipient (`pasejo recipient add --public-key <recipient>`), and the app opens the file through the system's file picker and keeps access to it. The app also creates a new store file where the person picks, with the phone as its only recipient, and opens a store file kept in a git repository, which it syncs over SSH with a deploy key of its own. One authentication opens the server's stores and every store file. The app lists stores and entries, reveals secrets, shows TOTP codes, and fills logins in apps and browsers through Android's autofill framework. In store files it also adds, edits, renames and removes secrets, generates passwords under the CLI's `secret generate` rules and defaults, adds and removes recipients and advances HOTP counters, writing the file back after each change. In a server's stores it adds, edits, renames and removes secrets as one commit each, where the person holds a writer grant and the server is reachable; a change another device made to the same secret meanwhile is shown before anything is replaced. Logins submitted in other apps and browsers can be saved into either kind of store. Approving devices is not implemented yet. The interface is translated into the same eight languages as the pasejo CLI.

The app needs Android 13 (API 33) or later and a secure lock screen.

## Security

- **Device keys.**
  - The device signs with an RFC 10073 `id-MLDSA87-ECDSA-P384-SHA512` composite key, the only kind a pasejo server accepts: an ECDSA P-384 key and an ML-DSA-87 key, and every signature carries both halves. The age identity is post-quantum, an X-Wing key (ML-KEM-768 plus X25519).
  - On phones whose key store supports Curve25519 (KeyMint 2), the P-384 key and the X25519 half of the age identity are generated and used inside the trusted execution environment, and the server receives the key store's attestation of the P-384 key. StrongBox holds neither P-384 nor Curve25519 keys, so on phones with StrongBox these keys also live in the trusted execution environment; StrongBox holds the keys that seal the rest.
  - The ML-DSA-87 seed and the ML-KEM seed, which no key store holds, are generated in memory and sealed under AES-256-GCM keys of the key store. Other phones generate every key in memory and seal it the same way. The age identity is sealed to a key that needs a biometric or the screen lock for every use; the signing key signs without one.
  - The app refuses to enroll when the key store keeps any of these keys in software, and keys are never backed up.
  - Releases before composite signatures signed with Ed25519, with or without an ML-DSA-65 half. The first start of a newer release replaces such a signing key and keeps the age identity, so store files and git repositories stay readable. A server device set up with the old key cannot be carried over: the app forgets it, says so once, and the server has to be set up again, where an admin approves the new device.
- **Server answers.** The core verifies every log, index and object against keys pinned on first use: the organization fingerprint and the server's checkpoint key. A server that withholds, swaps or rolls back data is detected.
- **Store files.** The app keeps the document URI, a label and the document's name of each store file; it reads the file at every unlock and keeps the decrypted store in memory only for the unlock period. Each change is written at once: the app reads the file, writes the edited store when the file is unchanged since it was read, and merges three ways with the device's key when it changed elsewhere. Conflicting entries are named and nothing is written; a write that fails keeps the change unsaved, marked in the store list, until it is saved again or the stores lock. A HOTP code is shown only once the file holds the advanced counter: for a store in a git repository, once the push that carries it was accepted. When a merge brings a higher counter from another device, the app shows no code and says why. A store with a recipient the phone cannot encrypt to, such as a plugin other than age-plugin-yubikey, stays read-only. A new store file is created through the system's document picker: the core encrypts an empty store to the phone alone, the app writes it to the chosen document, lists it and opens its entries, and a write that fails lists nothing and gives up the new document. The recipients screen of a store file lists each recipient with its key, marks the phone's own recipient, which cannot be removed, and adds age X25519 keys, SSH keys and age-plugin-yubikey recipients by their pasted public key; the core refuses a key the phone cannot encrypt to. Recipient changes are saved like secret edits. A removed recipient cannot read later saves, while copies and history of earlier versions stay readable with its key. The recipients screen also shows, under "On a computer", the command that adds the file to the CLI once a computer's key is a recipient (`pasejo store add --path <file> --name <name>`), naming the document as its provider reported it. The secret editor generates a password into the first line and keeps every other line; its length and its kinds of character start from the core's defaults, which the CLI shares. The "This phone" screen, reached from the stores screen's top bar, shows the phone's age recipient as a key card (its purpose, a short fingerprint of 16 base32 characters of its SHA-256, the full key on a tap, and Copy, Share and a QR code), its name among a store's recipients, the command that adds it to a store on a computer, and the stores it syncs with git repositories with their deploy keys' fingerprints; a phone without keys says so. A store file can be removed from the list, which gives up the app's access and keeps the file, or deleted together with the document where its provider allows that. Removing the device forgets the list, and the files stay where they are.
- **Git repositories.**
  - A store from a git repository is set up in three steps: the repository's SSH address (`ssh://` or `git@host:path`), branch and file path; a new deploy key to add to the repository with write access; and the SSH host key, whose SHA256 fingerprint the person compares with the one the git host publishes. The host key is pinned only on that confirmation, with its date, and the set-up survives the app being closed between steps. The store file must already exist on the branch; the app does not create it in the repository.
  - Each store has its own Ed25519 deploy key from a random 32-byte seed. The seeds are sealed under an AES-GCM key of Android's key store, in StrongBox where the phone has one, kept in the no-backup directory and deleted with the store. That key needs no authentication, so syncing works while the phone is locked; a deploy key reaches only its own repository, which holds the age-encrypted store file.
  - A host that presents another key stops every sync of that store until the person compares the new fingerprint and confirms it in the store's Sync section.
  - A save commits the file and pushes it. Without network the commit waits, the store says so, and further edits wait until it is pushed. A background job pushes waiting commits and fetches when the phone has network, retrying with backoff; it cannot decrypt, so a commit whose branch moved on waits for the next unlock, which merges it with the device's key. Unpushed commits are restored at unlock.
- **Google Password Manager.** The welcome screen offers a move from Google Password Manager, which creates a store file and then opens the import; the stores screen's menu opens the import and the export at any time. The import explains Google's "Export passwords", reads the chosen CSV file on the phone, and previews it against the chosen store file: the count, logins that apps use, entries sharing a name (saved as `<name>/<username>`), secrets of the same name already in the store (kept unless the person chooses to replace them) and entries that are left out (no password, a line break in a single-line value, no name or address). Passkeys, payment methods and addresses are not part of Google's export. The import is saved like any other edit, then the app asks before deleting the plaintext CSV file and offers the autofill-service dialog, the system's Passwords & passkeys settings and Chrome's "Autofill using another service" setting. App logins (`android://<hash>@<package>/`) become `androidapp://<package>` with an `android-cert` field. The export writes a store file in Google's CSV format through the document picker and names the entries Google skips or the file leaves out; the organization's `export_allowed` policy and the managed configuration's `export_allowed` both stop it.
- **Unlocking.** Store keys stay in memory for five minutes after an unlock, or less when managed configuration says so. They are dropped when the screen turns off. Secret values are fetched per reveal, so the server records every read.
- **Offline reads.** Only in organizations that allow them (`pasejo org settings --offline-reads true`). Each value the phone fetched is then also encrypted to the phone's own age key and kept in the device state. Without network, unlocking opens that copy with the same authentication; reads from it are reported to the server on the next online unlock. The copy is deleted when the organization stops allowing offline reads, when the device is removed, and on sign-out. A phone that stays offline cannot learn of the first two and reports nothing.
- **Autofill.**
  - The app trusts a web domain only when a browser from Google's list of privileged browsers reports it, matched by package name and signing certificate.
  - An app receives the credentials of a domain whose `/.well-known/assetlinks.json` names the app. The domains checked are the ones its package name spells and the other URLs of entries whose `url` names `androidapp://<package>`, at most eight per fill.
  - An app also receives entries whose `url` names `androidapp://<package>` and whose `android-cert` field holds the app's certificate fingerprint.
  - The chosen credential is released only when it still matches.
  - A one-time code is filled only when a URL of the entry names the requested host itself, also into a form that asks for nothing but the code. A TOTP code comes with the credential. A HOTP entry of a store file advances its counter, and its code reaches the form only once the file holds the advanced counter, for a store in a git repository once the push was accepted; a file that changed elsewhere is merged after one more authentication. A store the phone cannot write, a save that waits or fails, and a higher counter that another device wrote fill no code, and a form with only a code field says why. Server stores fill no HOTP codes.
- **Passkeys.** On Android 14 and later the app is a passkey provider for Credential Manager, which the person turns on under the system's Passwords & passkeys settings. Passkeys live in store files; the private key stays in the core, which signs with ES256, the signature counter at 0 and the backup flags set.
  - Signing in lists the passkeys of the relying party over the open store files without asking anything, or offers to unlock while the stores are closed. Using one asks the system's prompt (the unlock counts when the stores were closed) and sets the user-verified flag. A login whose `pasejo-confirm` asks for it is confirmed first, `pasejo-fill: never` hides its passkey, and `exact-host` offers it only to a page on the relying party's own host.
  - A browser counts only when it is on Google's list of privileged browsers, matched by package name and signing certificate. Credential Manager then reports the page's origin, which the core checks against the relying party, and the browser's hash of its client data is signed. An app is offered and signs with a relying party's passkeys only when that domain's `/.well-known/assetlinks.json` names the app. The core builds its client data with the origin `android:apk-key-hash:` and the base64url SHA-256 of the app's first signing certificate.
  - Creating a passkey offers each open store file that takes passkeys and that this phone can write. A store that more than one person reads takes passkeys only when its setting allows them, and a store in a git repository takes none. The passkey is named for the relying party, then for the relying party and the user name, then with a number. Its registration reaches the caller only once the file holds it. A relying party that excludes a passkey an open store holds is refused.
  - Passkeys in a server's stores are not offered yet.
- **Screens.** They are excluded from screenshots and the recents list. Copied passwords are marked sensitive and cleared after 45 seconds.

## Account sign-up

The welcome screen of the store flavor offers creating an account on a pasejo server from the phone, by default on the hosted service at app.pasejo.org. The account is guarded by a passkey that the core creates, signs with as the WebAuthn client and keeps in a store file of the phone's own, labelled `passkeys`, which the person places through the document picker. The server must list the app's origin, `android:apk-key-hash:` and the base64url SHA-256 of its signing certificate, in `[passkeys] app_origins`. The account is created only once the store file holds the passkey: the app keeps the device state, writes the file, and then asks the server, so a sign-up the app ended in the middle of finishes after the next start, and a passkey no account holds is taken out of the store again. The server shows the account's ten recovery codes once. Founding the first organization makes the phone its first device; whether the account may found one is the server's decision, through its `[orgs]` configuration or a subscription, which the app cannot buy yet. The sign-up asks for a second copy of the `passkeys` store, as another recipient or in a git repository, since the phone holds the only one. When the session ends, a passkey for the server's host in an open store file signs the device in again without a browser. No email address is asked for.

The app comes in two flavors of the same package and signing key. The store flavor (`store`) has the sign-up, whose server field starts at app.pasejo.org and takes any other server. The F-Droid flavor (`fdroid`) has no sign-up and no mention of the hosted service; its set-up screen connects to any server, app.pasejo.org included, and a passkey for a server's host in an open store file signs the device in again as in the store flavor. The sign-up lives in the package `wtf.metio.pasejo.hosted` and its activity's manifest entry, both in `app/src/store`. The rest of the app starts it by its class name and offers it only when the activity resolves, so the F-Droid flavor, which has neither, offers no sign-up.

A passkey's origin names the signing certificate, so an app origin listed in `[passkeys] app_origins` holds only for APKs signed with that certificate. Both flavors of a release carry the release certificate. F-Droid publishes the developer-signed APK only when its build reproduces `pasejo-fdroid-<version>.apk` and its metadata allows that certificate; an F-Droid build signed with F-Droid's own key has another origin, which a server must list as well before such a phone signs in with a passkey.

## Managed configuration

A device policy controller can set `server_url`, `organization`, `genesis_hash`, `checkpoint_key`, `max_unlock_seconds` and `allow_copy` (`app/src/main/res/xml/app_restrictions.xml`). Set values lock the matching fields of the set-up screen. `checkpoint_key` is the server's composite checkpoint key as unpadded base64url of its 2689 bytes.

## Building

The app compiles `pasejo-mobile` and `pasejo-git` from a pasejo checkout next to this one (`../pasejo`, or `-Ppasejo.dir=<path>`). `crates/pasejo-git` sits outside the pasejo workspace with its own `Cargo.lock`, so the build compiles it from its own manifest into `app/build/cargo-git` and packages `libpasejo_git.so` beside `libpasejo_mobile.so`. The toolchain:

- The JDK, Gradle and Rust come from [breto](https://github.com/metio/breto): run `eval "$(breto env)"`. The project has no Gradle wrapper; `.breto.edn` names the Gradle it builds with.
- The Android SDK, named in `local.properties` as `sdk.dir=<path>`. `dev/android-sdk.sh` installs the components CI installs (`platforms;android-36`, NDK `30.0.16248370`, build-tools, platform-tools) into `$ANDROID_HOME` (default `~/.local/share/android-sdk`), plus the emulator, the google_apis system image of the host's architecture and the AVD `pasejo36-gapis`, and writes `local.properties` when it is missing. It needs `sdkmanager` and `avdmanager` on `PATH` or in the SDK's `cmdline-tools/latest/bin`. The build runs on Linux and macOS hosts.
- The Rust targets `aarch64-linux-android` and `x86_64-linux-android`.

```sh
gradle assembleDebug                   # app/build/outputs/apk/{store,fdroid}/debug/app-*-debug.apk
gradle testStoreDebugUnitTest          # JVM tests, with the core and pasejo-server built for this computer
gradle connectedStoreDebugAndroidTest  # instrumented tests on a running emulator or phone
gradle connectedFdroidDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=wtf.metio.pasejo.FdroidBuildTest
dev/flavor-check.sh fdroid app/build/outputs/apk/fdroid/debug/app-fdroid-debug.apk   # no sign-up, no app.pasejo.org
```

The store flavor's tests cover the F-Droid flavor's, since the store flavor only adds the sign-up and its tests; `FdroidBuildTest` checks that the F-Droid flavor offers no sign-up.

The debug build of either flavor is `wtf.metio.pasejo.debug`, named "pasejo dev", and installs next to the release build. It is a separate device with its own keys, and signs in through `wtf.metio.pasejo.debug:/auth`, which a server accepts only once its configuration lists it:

```toml
[apps]
redirect_uris = ["wtf.metio.pasejo:/auth", "wtf.metio.pasejo.debug:/auth"]
```

Instrumented test runs install and remove only the debug build, so a release build on the same phone keeps its device.

The Gradle build cross-compiles both crates for `arm64-v8a` and `x86_64` and generates their Kotlin bindings with UniFFI (packages `wtf.metio.pasejo.core` and `wtf.metio.pasejo.git`). QR codes come from ZXing's `core` library (Apache-2.0, pure Java, no Android dependencies), and background sync from AndroidX WorkManager. The instrumented tests create keys without the authentication requirement, so they run on an emulator without a lock screen. The autofill tests make pasejo the system's autofill service, and the managed-configuration tests make the test APK device owner, which works only on a device without accounts, such as a fresh emulator; both restore the device afterwards. Emulators keep keys in software, so the test that requires secure hardware runs only on a phone. CI (`.github/workflows/verify.yml`) builds against the `main` branch of metio/pasejo and runs both suites, the instrumented one on an API 36 emulator.

The instrumented suite also runs in a work profile, with the test APK as the profile's owner, which leaves the personal profile's apps and settings alone. A profile created with `pm` has not finished its setup, and Android offers no autofill there until it has:

```sh
adb shell pm create-user --profileOf 0 --managed Work      # prints the profile's user id, here 10
adb shell am start-user -w 10
adb shell settings --user 10 put secure user_setup_complete 1
adb install --user 10 -t app/build/outputs/apk/store/debug/app-store-debug.apk
adb install --user 10 -t app/build/outputs/apk/androidTest/store/debug/app-store-debug-androidTest.apk
adb shell dpm set-profile-owner --user 10 wtf.metio.pasejo.debug.test/wtf.metio.pasejo.testapp.TestAdmin
adb shell am instrument --user 10 -w -r wtf.metio.pasejo.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell pm remove-user 10
```

The autofill tests change the global autofill log level for their run and put it back afterwards.

`model/routes.qnt` is a [Quint](https://quint-lang.org) model of the main screen's routing: the screen `MainModel.render()` draws for its state, what back and each screen's actions change, and what every reachable state keeps. Its invariants say that a screen with a back arrow leaves on back, that a screen the person opened goes back to the one they opened it from, that no screen is a dead end, and that no typed secret, recipient or conflict stays while the stores are locked. `RouteModelReplayTest` replays its traces against `MainModel` and the test fakes, comparing the screen, its back arrow, the store it shows and that store's secrets after every step. A change to the routing changes the model too:

```sh
cd model
eval "$(breto env)"              # Node, from model/.breto.edn
npm ci
npm run typecheck && npm test && npm run simulate
./traces.sh traces               # the committed witness traces; ./traces.sh DIR SEED 300 adds random runs
PASEJO_MODEL_TRACES=DIR gradle testStoreDebugUnitTest --tests wtf.metio.pasejo.RouteModelReplayTest   # from the root, in its breto env
```

CI checks the model and replays 300 fresh random traces with the committed ones on every run.

## Releases

A push to `main` that changes `app/`, the Gradle build files, `pasejo.ref` or `.github/workflows/release.yml` releases the app. The version is a calendar version, the UTC date and time of the release as `YYYY.M.DHHMMSS` (such as `2026.11.18071819`), and the version code counts the seconds from 2026-01-01 UTC to that time, so every release has a larger one. `main` carries the placeholder version `dev`: the release workflow writes the version into `app/build.gradle.kts` with `dev/set-version.sh`, commits that on top of the pushed commit and tags the commit with the version, without merging it into `main`. The core of a release carries the release's day `YYYY.M.D` (`dev/set-core-version.sh` runs the core's own `dev/set-version.sh`), because the core compares its version with an organization's `min_client_version`, which names a day; a core built outside the release reports `1.0.0`, older than every release. The app builds the metio/pasejo commit named in `pasejo.ref`, in Verify and in releases alike; to move the core, change that file. A pull request may name a core commit that is not merged yet, but the merge queue and the release workflow accept only commits on pasejo's `main`.

`.github/workflows/release.yml` builds both flavors, signs them with the release key and publishes them, the store flavor as `pasejo-<version>.apk` and the F-Droid flavor as `pasejo-fdroid-<version>.apk`, with a `SHA256SUMS` file signed by cosign (keyless, a Sigstore bundle next to it). Both APKs are signed by the certificate with SHA-256 `ff117c4cada7bdb1c000989519c95e3e2d0f0611520302495615346052d8a3ed`; check a download with `apksigner verify --print-certs`. The store listing for F-Droid lives in `fastlane/metadata/android/`. F-Droid builds the `fdroid` flavor (`gradle: [fdroid]` in its metadata) and, for a reproducible build, compares it with `pasejo-fdroid-<version>.apk`.

## License

0BSD, see `LICENSES/0BSD.txt`.
