# ARVR for iPhone

The iPhone version of the Android app in `../android/`: two to five photos become an editable room, and
furniture is placed in it at real size with a fit check. There is no Live AR.

- `Sources/RoomCore`: room format, fit checks, editor, catalog and scan client. No UI.
- `App`: the SwiftUI and SceneKit app. It bundles the models and previews straight from
  `../android/app/src/main`.
- `Tests`: run on a Mac with `swift test --package-path ios`.

To run the app you need a Mac with Xcode 16 or newer. Open `ios/App/ARVR.xcodeproj`, choose your team
under Signing & Capabilities, and run it on an iPhone with iOS 17 or newer.

To scan, start `scripts/start_recon_server.ps1` on the computer with the GPU and enter the address and
token it prints under Scan. The phone must be on the same Wi-Fi.

The room and scan formats are shared with Android and `../services/room-recon` (see `../shared/openapi.json`),
so change them together. A floor that was not seen stays `CAUTION`; never turn it into `CLEAR` silently.
