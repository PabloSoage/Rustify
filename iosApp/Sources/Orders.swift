// iosApp/Sources/Orders.swift
//
// Rustify in the Shortcuts app and with Siri: the orders the computer takes from a command line (Orders.kt).

import AppIntents
import RustifyKit

enum PlayerOrder: String, AppEnum {
    case play, pause, toggle, next, previous, like

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Order"
    static var caseDisplayRepresentations: [PlayerOrder: DisplayRepresentation] = [
        .play: "Play",
        .pause: "Pause",
        .toggle: "Play or pause",
        .next: "Next song",
        .previous: "Previous song",
        .like: "Like the song",
    ]
}

struct OrderFailed: Error, CustomLocalizedStringResourceConvertible {
    let why: String
    var localizedStringResource: LocalizedStringResource { "\(why)" }
}

@MainActor
private func obey(_ order: String, _ value: String?) async throws -> String {
    if let why = try await IosOrders.shared.run(order: order, value: value) { throw OrderFailed(why: why) }
    return IosOrders.shared.playing() ?? ""
}

/// The player's buttons, without opening the app.
struct ControlRustify: AppIntent {
    static var title: LocalizedStringResource = "Control Rustify"

    @Parameter(title: "Order", default: .toggle)
    var order: PlayerOrder

    init() {}
    init(_ order: PlayerOrder) { self.order = order }

    func perform() async throws -> some IntentResult & ReturnsValue<String> {
        .result(value: try await obey(order.rawValue, nil))
    }
}

/// A song by its name or its link. The app opens: finding a song takes it longer than iOS gives one in the background.
struct PlayInRustify: AppIntent {
    static var title: LocalizedStringResource = "Play in Rustify"
    static var openAppWhenRun = true

    @Parameter(title: "Song, artist or link")
    var song: String

    func perform() async throws -> some IntentResult & ReturnsValue<String> {
        .result(value: try await obey("play", song))
    }
}

struct RustifyShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: ControlRustify(.play), phrases: ["Play music in \(.applicationName)"], shortTitle: "Play", systemImageName: "play.fill")
        AppShortcut(intent: ControlRustify(.pause), phrases: ["Pause \(.applicationName)"], shortTitle: "Pause", systemImageName: "pause.fill")
        AppShortcut(intent: ControlRustify(.next), phrases: ["Next song in \(.applicationName)"], shortTitle: "Next song", systemImageName: "forward.fill")
    }
}

/// Lets it start the music from the background.
@available(iOS 17.0, *)
extension ControlRustify: AudioPlaybackIntent {}
