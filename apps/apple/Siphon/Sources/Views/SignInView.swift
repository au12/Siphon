import SwiftUI
import AuthenticationServices
import SiphonCore

struct SignInView: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @Environment(\.webAuthenticationSession) private var webAuth
    #if os(macOS)
    @Environment(\.openURL) private var openURL
    #endif
    @State private var linkCode: String?
    @State private var working = false
    @State private var error: String?
    @State private var task: Task<Void, Never>?
    @State private var appear = false

    var body: some View {
        VStack(spacing: 28) {
            Spacer()
            BrandMark(size: 96)
                .scaleEffect(appear ? 1 : 0.7)
                .opacity(appear ? 1 : 0)
            VStack(spacing: 10) {
                Text("Siphon").font(.display(44)).foregroundStyle(theme.text)
                Text("Your Plex library, downloaded and checked to play anywhere.")
                    .font(.headline.weight(.regular)).foregroundStyle(theme.text2).multilineTextAlignment(.center)
            }
            .opacity(appear ? 1 : 0)
            Spacer()
            VStack(spacing: 14) {
                if let linkCode {
                    VStack(spacing: 8) {
                        Text("On any device, go to").font(.subheadline).foregroundStyle(theme.text2)
                        Text("plex.tv/link").font(.title3.weight(.semibold)).foregroundStyle(theme.accent)
                        Text(linkCode).font(.system(size: 40, weight: .bold, design: .monospaced)).kerning(8).foregroundStyle(theme.text)
                            .textSelection(.enabled)
                        HStack(spacing: 8) { ProgressView(); Text("Waiting for Plex…").font(.footnote).foregroundStyle(theme.text3) }
                    }
                    .frame(maxWidth: .infinity)
                    .card(theme, padding: 20)
                    Button("Cancel") { cancel() }.buttonStyle(SecondaryButtonStyle())
                } else {
                    Button { signInWithBrowser() } label: {
                        HStack { if working { ProgressView().tint(theme.onAccent) }; Text("Sign in with Plex") }
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(working)
                    Button("Use a code at plex.tv/link instead") { signInWithCode() }
                        .font(.footnote.weight(.medium)).foregroundStyle(theme.accent).buttonStyle(.plain)
                        .disabled(working)
                }
                if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
                Text("Converting downloads to smaller sizes uses Plex's Downloads feature and needs Plex Pass. Siphon is free, with no purchases inside, and talks only to Plex.")
                    .font(.caption).foregroundStyle(theme.text3).multilineTextAlignment(.center).padding(.top, 6)
            }
            .frame(maxWidth: 420)
        }
        .padding(28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(
            RadialGradient(colors: [theme.surface3, theme.bg], center: UnitPoint(x: 0.5, y: 0.25), startRadius: 10, endRadius: 600)
                .ignoresSafeArea()
        )
        .onAppear { withAnimation(.spring(response: 0.7, dampingFraction: 0.7).delay(0.1)) { appear = true } }
        .onDisappear { task?.cancel() }
    }

    private func signInWithBrowser() {
        error = nil
        working = true
        task = Task {
            defer { working = false }
            do {
                let pin = try await session.createPin(strong: true)
                let url = session.authURL(pin)
                // Poll and show the Plex page at the same time; whichever finishes first wins.
                let token: String? = try await withThrowingTaskGroup(of: String?.self) { group in
                    group.addTask { try await session.waitForToken(pin) }
                    group.addTask {
                        #if os(iOS)
                        _ = try? await webAuth.authenticate(using: url, callbackURLScheme: "siphon", preferredBrowserSession: .shared)
                        #else
                        _ = try? await webAuth.authenticate(using: url, callbackURLScheme: "siphon", preferredBrowserSession: .shared)
                        #endif
                        // The page closed: give the PIN a few more seconds to be approved.
                        for _ in 0..<6 {
                            if let t = try? await session.tv.checkPin(pin.id).authToken, !t.isEmpty { return t }
                            try await Task.sleep(nanoseconds: 1_000_000_000)
                        }
                        return nil
                    }
                    for try await result in group {
                        if let result { group.cancelAll(); return result }
                    }
                    return nil
                }
                guard let token else { error = "Sign-in was cancelled."; return }
                try await session.complete(token: token)
            } catch is CancellationError {
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private func signInWithCode() {
        error = nil
        task = Task {
            do {
                let pin = try await session.createPin(strong: false)
                linkCode = pin.code
                let token = try await session.waitForToken(pin)
                try await session.complete(token: token)
            } catch is CancellationError {
            } catch {
                self.error = error.localizedDescription
            }
            linkCode = nil
        }
    }

    private func cancel() {
        task?.cancel()
        task = nil
        linkCode = nil
        working = false
    }
}
