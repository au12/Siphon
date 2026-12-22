import SwiftUI
import SiphonCore

/// Switch between the people in a Plex Home. Protected profiles ask for their PIN.
struct ProfileSwitcher: View {
    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @Environment(\.theme) private var theme
    @State private var pinFor: PlexHomeUser?
    @State private var pin = ""
    @State private var working: Int?
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 14) {
                    if session.homeUsers.isEmpty {
                        ProgressView().padding(40)
                    }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 110), spacing: 18)], spacing: 22) {
                        ForEach(session.homeUsers) { user in
                            Button { choose(user) } label: { avatar(user) }
                                .buttonStyle(.plain)
                                .disabled(working != nil)
                        }
                    }
                    if let error { Banner(kind: .error, icon: "exclamationmark.triangle", text: error) }
                    Text("Downloads stay on this device for everyone. Each download keeps the watch state of the profile that downloaded it.")
                        .font(.ui(.footnote)).foregroundStyle(theme.text3).multilineTextAlignment(.center).padding(.top, 8)
                }
                .padding(24)
            }
            .screenBackground(theme)
            .navigationTitle("Who's watching?")
            .inlineTitle()
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .task { await session.loadHomeUsers() }
            .alert("Enter the PIN for \(pinFor?.title ?? "")", isPresented: Binding(get: { pinFor != nil }, set: { if !$0 { pinFor = nil; pin = "" } })) {
                SecureField("PIN", text: $pin)
                    #if os(iOS)
                    .keyboardType(.numberPad)
                    #endif
                Button("Switch") { if let user = pinFor { switchTo(user, pin: pin) }; pin = "" }
                Button("Cancel", role: .cancel) { pin = "" }
            }
        }
    }

    private func avatar(_ user: PlexHomeUser) -> some View {
        let current = session.account?.id == user.id
        return VStack(spacing: 8) {
            ZStack {
                Circle().fill(theme.surface2)
                if let thumb = user.thumb, let url = URL(string: thumb) {
                    AsyncImage(url: url) { $0.resizable().scaledToFill() } placeholder: { initials(user) }
                        .clipShape(Circle())
                } else {
                    initials(user)
                }
                if working == user.id { Circle().fill(.black.opacity(0.45)); ProgressView() }
            }
            .frame(width: 84, height: 84)
            .overlay(Circle().stroke(current ? theme.accent : theme.line, lineWidth: current ? 3 : 1))
            HStack(spacing: 4) {
                if user.protected { Image(systemName: "lock.fill").font(.ui(.caption2)) }
                Text(user.title).font(.ui(.subheadline).weight(current ? .semibold : .regular)).lineLimit(1)
            }
            .foregroundStyle(current ? theme.accent : theme.text)
            if user.restricted { Text("Managed").font(.ui(.caption2)).foregroundStyle(theme.text3) }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(user.title)\(current ? ", current profile" : "")\(user.protected ? ", needs a PIN" : "")")
    }

    private func initials(_ user: PlexHomeUser) -> some View {
        Text(String(user.title.prefix(1)).uppercased()).font(.ui(.title).weight(.semibold)).foregroundStyle(theme.text2)
    }

    private func choose(_ user: PlexHomeUser) {
        guard session.account?.id != user.id else { dismiss(); return }
        if user.protected { pinFor = user } else { switchTo(user, pin: nil) }
    }

    private func switchTo(_ user: PlexHomeUser, pin: String?) {
        working = user.id
        error = nil
        Task {
            defer { working = nil }
            do {
                try await session.switchUser(user, pin: pin)
                AppModel.shared.libraryVersion += 1
                dismiss()
            } catch PlexError.wrongPin {
                error = "That PIN isn't right."
            } catch {
                self.error = "Couldn't switch to \(user.title): \(error.localizedDescription)"
            }
        }
    }
}
