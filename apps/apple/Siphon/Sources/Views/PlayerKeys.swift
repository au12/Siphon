#if os(iOS)
import SwiftUI
import UIKit

/// The keys of a keyboard connected to an iPad or iPhone, while a player is open. The app delegate offers them to the
/// system (it's the last to be asked, whatever is on screen), so nothing in the player holds the keyboard: a focusable
/// view or a first responder of our own brought the on-screen keyboard up over the picture as soon as one of the
/// player's menus opened.
@MainActor
enum PlayerKeys {
    typealias Action = (_ character: String, _ key: KeyEquivalent, _ shift: Bool, _ held: Bool) -> Bool

    fileprivate static weak var target: Target.Anchor?
    private static var last = ""
    private static var lastAt = Date.distantPast

    private static let special: [(String, KeyEquivalent)] = [
        (" ", .space), (UIKeyCommand.inputLeftArrow, .leftArrow), (UIKeyCommand.inputRightArrow, .rightArrow), (UIKeyCommand.inputEscape, .escape),
    ]

    private static let all: [UIKeyCommand] = {
        let far = [UIKeyCommand.inputLeftArrow, UIKeyCommand.inputRightArrow].map {
            UIKeyCommand(input: $0, modifierFlags: .shift, action: #selector(AppDelegate.playerKey))
        }
        let plain = (special.map(\.0) + "kjlc[]ni0123456789".map(String.init)).map {
            UIKeyCommand(input: $0, modifierFlags: [], action: #selector(AppDelegate.playerKey))
        }
        (far + plain).forEach { $0.wantsPriorityOverSystemBehavior = true }
        return far + plain
    }()

    /// None without a player, or with something over it (the subtitle search needs the keys for typing).
    static var commands: [UIKeyCommand]? { target?.isOnTop == true ? all : nil }

    /// A key held down sends its command again and again, with nothing in it that says so.
    static func pressed(_ command: UIKeyCommand) {
        guard let input = command.input, let target, target.isOnTop else { return }
        let held = input == last && Date().timeIntervalSince(lastAt) < 0.2
        last = input
        lastAt = Date()
        let key = special.first { $0.0 == input }?.1 ?? KeyEquivalent(Character(input))
        _ = target.action?(input, key, command.modifierFlags.contains(.shift), held)
    }

    /// Goes behind the player that answers the keys, for as long as it's there.
    struct Target: UIViewRepresentable {
        var action: Action

        func makeUIView(context: Context) -> Anchor {
            let view = Anchor()
            view.isUserInteractionEnabled = false
            PlayerKeys.target = view
            return view
        }

        func updateUIView(_ view: Anchor, context: Context) { view.action = action }

        final class Anchor: UIView {
            var action: Action?

            var isOnTop: Bool {
                guard window != nil else { return false }
                var responder: UIResponder? = self
                while let r = responder {
                    if (r as? UIViewController)?.presentedViewController != nil { return false }
                    // The player's own cover is presented by the page under it, which is as far as this has to look.
                    if (r as? UIViewController)?.presentingViewController != nil { break }
                    responder = r.next
                }
                return true
            }
        }
    }
}
#endif
