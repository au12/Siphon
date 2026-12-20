import SwiftUI
import SiphonCore

/// Join someone's Watch Together session: found nearby on the network, or by address (a tailnet, where Bonjour
/// doesn't reach). To host, start playing something and pick Watch together in the player.
struct WatchTogetherView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.theme) private var theme
    @State private var together = WatchTogether.shared
    @State private var address = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if together.nearby.isEmpty {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Looking for people watching nearby…").foregroundStyle(theme.text2)
                        }
                    }
                    ForEach(together.nearby) { peer in
                        Button { together.join(peer) } label: {
                            HStack {
                                Image(systemName: "person.2.fill").foregroundStyle(theme.accent).frame(width: 28)
                                Text(peer.name).foregroundStyle(theme.text)
                                Spacer()
                                Text("Join").font(.subheadline.weight(.semibold)).foregroundStyle(theme.accent)
                            }
                        }
                    }
                } header: {
                    Text("Nearby")
                } footer: {
                    Text("To host, start playing something and pick Watch together in the player. Everyone plays their own copy, so each person needs the title downloaded or their Plex server in reach.")
                }
                .listRowBackground(theme.surface)

                Section {
                    TextField("Address, like 100.101.102.103", text: $address)
                        .autocorrectionDisabled()
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                        #endif
                    Button("Join by address") { together.join(address: address) }
                        .disabled(address.trimmingCharacters(in: .whitespaces).isEmpty)
                } header: {
                    Text("By address")
                } footer: {
                    Text("For Tailscale and other networks where people nearby don't show up. Ask the host for their device's address.")
                }
                .listRowBackground(theme.surface)

                if let status = together.status {
                    Section { Text(status).foregroundStyle(theme.text2) }.listRowBackground(theme.surface)
                }
            }
            .formStyle(.grouped)
            .scrollContentBackground(.hidden)
            .background(theme.bg.ignoresSafeArea())
            .navigationTitle("Watch Together")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .onAppear { together.browse() }
            .onDisappear { together.stopBrowsing() }
            .onChange(of: together.hostItem) { _, item in if item != nil { dismiss() } }
        }
    }
}
