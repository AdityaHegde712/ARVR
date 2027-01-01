import SwiftUI

@main
struct ARVRApp: App {
    @StateObject private var room = RoomModel()

    var body: some Scene {
        WindowGroup {
            RoomScreen(room: room)
                .preferredColorScheme(.dark)
        }
    }
}
