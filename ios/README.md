# ARVR for iPhone

The iPhone version of the Android app in `../android/`: two to five photos become an editable room, and
furniture is placed in it at real size with a fit check. There is no Live AR.

- `Sources/RoomCore`: room format, fit checks, editor, catalog and scan client. No UI.
- `App`: the SwiftUI and SceneKit app. It bundles the models and previews straight from
  `../android/app/src/main`.
- `Tests`: run on a Mac with `swift test --package-path ios`.

To run the app you need a Mac with Xcode 16 or newer. Open `ios/App/ARVR.xcodeproj`, choose your team
under Signing & Capabilities, and run it on an iPhone with iOS 17 or newer.

GitHub's Mac tests every push to this branch, opens the app in a simulator (the screenshot is attached to
the run) and archives it for iPhone. The archive is unsigned, so it cannot be installed or uploaded yet.

To scan, start `scripts/start_recon_server.ps1` on the computer with the GPU and enter the address and
token it prints under Scan. The phone must be on the same Wi-Fi.

Between the phone and a private address the photos and the token travel over plain http. The server tries to
delete the photos after a scan, and removes leftovers older than a day only when it starts or is asked
about a job. Settle whether that is data collection before answering Apple's App Privacy questions.

The room and scan formats are shared with Android and `../services/room-recon` (see `../shared/openapi.json`),
so change them together. A floor that was not seen stays `CAUTION`; never turn it into `CLEAR` silently.
