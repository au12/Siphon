import SwiftUI
import CoreImage.CIFilterBuiltins
import SiphonCore

/// Sign in with Plex, natively: email or username and password (and the authenticator code when the account uses
/// two-step verification). Accounts made with Google, Apple or Facebook have no Plex password, so they use a code at
/// plex.tv/link instead, which continues by itself once approved. No web views.
struct SignInView: View {
    @Environment(Session.self) private var session
    @Environment(\.theme) private var theme
    @Environment(\.openURL) private var openURL

    private enum Field: Hashable { case login, password, code }
    @State private var login = ""
    @State private var password = ""
    @State private var code = ""
    @State private var showPassword = false
    @State private var needsCode = false
    @State private var working = false
    @State private var error: String?
    @State private var linkCode: String?
    @State private var copied = false
    @State private var task: Task<Void, Never>?
    @State private var appear = false
    @FocusState private var focus: Field?

    var body: some View {
        ScrollView {
            VStack(spacing: 26) {
                VStack(spacing: 12) {
                    BrandMark(size: 84)
                        .scaleEffect(appear ? 1 : 0.7)
                        .opacity(appear ? 1 : 0)
                    Text("Siphon").font(.display(42)).foregroundStyle(theme.text)
                    Text("Your Plex library, downloaded and checked to play anywhere.")
                        .font(.ui(.body)).foregroundStyle(theme.text2).multilineTextAlignment(.center)
                }
                .padding(.top, 36)
                .opacity(appear ? 1 : 0)

                if let linkCode { codePanel(linkCode) } else { form }

                Text("Your password goes only to Plex. Siphon keeps just Plex's sign-in token, in the Keychain. Converting downloads to smaller sizes needs Plex Pass.")
                    .font(.ui(.caption)).foregroundStyle(theme.text3).multilineTextAlignment(.center)
            }
            .frame(maxWidth: 420)
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(
            RadialGradient(colors: [theme.surface3, theme.bg], center: UnitPoint(x: 0.5, y: 0.2), startRadius: 10, endRadius: 640)
                .ignoresSafeArea()
        )
        .onAppear {
            withAnimation(.spring(response: 0.7, dampingFraction: 0.7).delay(0.1)) { appear = true }
            focus = .login
        }
        .onDisappear { task?.cancel() }
        .animation(.easeInOut(duration: 0.2), value: needsCode)
        .animation(.easeInOut(duration: 0.2), value: linkCode)
    }

    // MARK: Email and password

    private var form: some View {
        VStack(spacing: 14) {
            VStack(spacing: 0) {
                field(icon: "person") {
                    TextField("Email or username", text: $login)
                        .textContentType(.username)
                        .autocorrectionDisabled()
                        #if os(iOS)
                        .keyboardType(.emailAddress)
                        .textInputAutocapitalization(.never)
                        #endif
                        .submitLabel(.next)
                        .focused($focus, equals: .login)
                        .onSubmit { focus = .password }
                        .accessibilityIdentifier("signin-login")
                }
                Divider().overlay(theme.line)
                field(icon: "lock") {
                    Group {
                        if showPassword {
                            TextField("Password", text: $password)
                        } else {
                            SecureField("Password", text: $password)
                        }
                    }
                    .textContentType(.password)
                    .autocorrectionDisabled()
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    #endif
                    .submitLabel(needsCode ? .next : .go)
                    .focused($focus, equals: .password)
                    .onSubmit { if needsCode { focus = .code } else { submit() } }
                    .accessibilityIdentifier("signin-password")
                    Button { showPassword.toggle() } label: {
                        Image(systemName: showPassword ? "eye.slash" : "eye").foregroundStyle(theme.text3)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(showPassword ? "Hide password" : "Show password")
                }
                if needsCode {
                    Divider().overlay(theme.line)
                    field(icon: "number") {
                        TextField("6-digit code from your authenticator", text: $code)
                            .textContentType(.oneTimeCode)
                            #if os(iOS)
                            .keyboardType(.numberPad)
                            #endif
                            .focused($focus, equals: .code)
                            .onChange(of: code) { _, v in
                                let digits = String(v.filter(\.isNumber).prefix(6))
                                if digits != v { code = digits }
                                if digits.count == 6 { submit() }
                            }
                            .accessibilityIdentifier("signin-code")
                    }
                    .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .background(theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(theme.line))

            if let error {
                Banner(kind: .error, icon: "exclamationmark.triangle", text: error)
                    .transition(.opacity)
            }

            Button { submit() } label: {
                HStack(spacing: 8) {
                    if working { ProgressView().tint(theme.onAccent) }
                    Text(working ? "Signing in…" : "Sign in")
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(PrimaryButtonStyle())
            .accessibilityIdentifier("signin-submit")

            VStack(spacing: 6) {
                Text("Signed up with Google, Apple or Facebook?").font(.ui(.footnote)).foregroundStyle(theme.text3)
                Button("Sign in with a code instead") { startCode() }
                    .font(.ui(.footnote).weight(.semibold)).foregroundStyle(theme.accent).buttonStyle(.plain)
            }
            .padding(.top, 4)
        }
    }

    private func field<Content: View>(icon: String, @ViewBuilder _ content: () -> Content) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon).foregroundStyle(theme.text3).frame(width: 20)
            content()
        }
        .font(.ui(.body))
        .foregroundStyle(theme.text)
        .padding(.horizontal, 16)
        .frame(minHeight: 52)
    }

    private func submit() {
        guard !working else { return }
        let login = login.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !login.isEmpty else { error = "Enter the email or username of your Plex account."; focus = .login; return }
        guard !password.isEmpty else { error = "Enter your Plex password."; focus = .password; return }
        if needsCode && code.count < 6 { error = "Enter the 6-digit code from your authenticator app."; focus = .code; return }
        error = nil
        working = true
        task = Task {
            defer { working = false }
            do {
                try await session.signIn(login: login, password: password, code: needsCode ? code : nil)
            } catch PlexError.verificationRequired {
                needsCode = true
                focus = .code
            } catch is CancellationError {
            } catch {
                self.error = error.localizedDescription
                if needsCode { code = "" }
            }
        }
    }

    // MARK: Code at plex.tv/link

    private func codePanel(_ code: String) -> some View {
        VStack(spacing: 16) {
            VStack(spacing: 6) {
                Text("Go to plex.tv/link on any device and enter").font(.ui(.subheadline)).foregroundStyle(theme.text2)
                    .multilineTextAlignment(.center)
                Text(code)
                    .font(.system(size: 44, weight: .bold, design: .monospaced)).kerning(10)
                    .foregroundStyle(theme.text)
                    .textSelection(.enabled)
                    .accessibilityLabel("Code \(code.map(String.init).joined(separator: " "))")
            }
            HStack(spacing: 10) {
                Button {
                    #if os(iOS)
                    UIPasteboard.general.string = code
                    #else
                    NSPasteboard.general.clearContents(); NSPasteboard.general.setString(code, forType: .string)
                    #endif
                    copied = true
                    Task { try? await Task.sleep(nanoseconds: 1_500_000_000); copied = false }
                } label: { Label(copied ? "Copied" : "Copy code", systemImage: copied ? "checkmark" : "doc.on.doc") }
                .buttonStyle(SecondaryButtonStyle())
                Button { openURL(URL(string: "https://plex.tv/link")!) } label: { Label("Open plex.tv/link", systemImage: "safari") }
                    .buttonStyle(SecondaryButtonStyle())
            }
            if let qr = Self.qr("https://plex.tv/link") {
                VStack(spacing: 6) {
                    qr.interpolation(.none).resizable().frame(width: 132, height: 132)
                        .padding(10).background(.white, in: RoundedRectangle(cornerRadius: 12))
                    Text("Or scan this with your phone").font(.ui(.caption)).foregroundStyle(theme.text3)
                }
            }
            HStack(spacing: 8) {
                ProgressView()
                Text("Siphon continues by itself once you approve.").font(.ui(.footnote)).foregroundStyle(theme.text3)
            }
            if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
            Button("Back to email and password") { cancelCode() }
                .font(.ui(.footnote).weight(.semibold)).foregroundStyle(theme.accent).buttonStyle(.plain)
        }
        .frame(maxWidth: .infinity)
        .padding(20)
        .background(theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(theme.line))
    }

    private func startCode() {
        error = nil
        focus = nil
        task?.cancel()
        task = Task {
            while !Task.isCancelled {
                do {
                    let pin = try await session.createPin(strong: false)
                    linkCode = pin.code
                    let token = try await session.waitForToken(pin)
                    try await session.complete(token: token)
                    return
                } catch PlexError.pinExpired {
                    // Codes last 15 minutes: make a new one rather than leave a dead code on screen.
                    continue
                } catch is CancellationError {
                    return
                } catch {
                    self.error = error.localizedDescription
                    try? await Task.sleep(nanoseconds: 3_000_000_000)
                }
            }
        }
    }

    private func cancelCode() {
        task?.cancel()
        task = nil
        linkCode = nil
        error = nil
    }

    private static func qr(_ text: String) -> Image? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage,
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        #if os(iOS)
        return Image(uiImage: UIImage(cgImage: cg))
        #else
        return Image(nsImage: NSImage(cgImage: cg, size: output.extent.size))
        #endif
    }
}
