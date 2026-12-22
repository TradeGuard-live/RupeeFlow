import SwiftUI
import AuthenticationServices
import CryptoKit
import FirebaseAuth
import FirebaseCore
import RupeeFlowCore

struct RootView: View {
    @EnvironmentObject var store: CloudStore
    @Binding var token: String
    @State private var email = ""
    @State private var password = ""
    @State private var name = ""
    @State private var nonce: String?
    @State private var claims: [String] = []
    @State private var deleteAccount = false
    @State private var appleLink = false
    @State private var deletingApple = false
    var body: some View {
        NavigationStack {
            Form {
                if !store.configured { Text("Cloud sharing is not configured. Add the Firebase client configuration before using shared groups.") }
                else if store.uid == nil { authentication }
                else if !store.verified {
                    Text("Verify your email to use shared groups.")
                    Button("Send verification email") { store.run { try await store.auth.currentUser?.sendEmailVerification() } }
                    Button("I've verified my email") { store.run { try await store.refresh() } }
                    Button("Sign out") { store.run { try store.signOut() } }
                } else {
                    Section("Groups") {
                        ForEach(store.rows.filter { $0.kind == "group" && $0.fields["deleted"] as? Bool != true }) { row in
                            NavigationLink(row.fields["name"] as? String ?? "Group") { GroupView(gid: row.groupId).id(store.uid) }
                        }
                        TextField("New group name", text: $name)
                        Button("Create shared group") { store.run { _ = try await store.createGroup(name: name); name = "" } }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    Section("Invitation") {
                        TextField("Link or invitation token", text: $token).textInputAutocapitalization(.never)
                        Button("Request to join") { store.run { try await store.claim(cleanToken) } }
                        Button("Review claims as leader") { store.run { claims = try await store.claims(cleanToken) } }
                        ForEach(claims, id: \.self) { uid in Button("Approve \(uid)") { store.run { try await store.approve(cleanToken, claimant: uid); claims.removeAll { $0 == uid } } } }
                        Text("A request grants no access until the leader approves the correct account.")
                    }
                    Section("Account") {
                        Text(store.auth.currentUser?.email ?? "Signed in")
                        Button("Link Google") { store.run { try await store.google(link: true) } }
                        Toggle("Link Apple to this account", isOn: $appleLink)
                        appleButton
                        TextField("Email to link", text: $email).textInputAutocapitalization(.never)
                        SecureField("Password", text: $password)
                        Button("Link email and password") { store.run { _ = try await store.auth.currentUser?.link(with: EmailAuthProvider.credential(withEmail: email, password: password)) } }
                        Button("Leave groups I do not lead") { store.run { try await store.leaveEligibleGroups() } }
                        Button("Sign out") { store.run { try store.signOut() } }
                        Button("Delete account", role: .destructive) { deleteAccount = true }
                    }
                }
                if store.busy { ProgressView() }
                if let error = store.error { Text(error).foregroundStyle(.red) }
            }
            .navigationTitle("RupeeFlow")
            .disabled(store.busy)
            .alert("Delete account?", isPresented: $deleteAccount) {
                Button("Delete", role: .destructive) {
                    if store.auth.currentUser?.providerData.contains(where: { $0.providerID == "apple.com" }) == true { deletingApple = true }
                    else { store.run { try await store.deleteAccount() } }
                }; Button("Cancel", role: .cancel) {}
            } message: { Text("Leave all groups first, transferring leadership where needed. Shared financial history remains with the group. Recent sign-in is required.") }
            .sheet(isPresented: $deletingApple) { VStack { Text("Sign in with Apple to revoke access and delete your account."); appleButton }.padding() }
            .onChange(of: store.uid) { _ in email = ""; password = ""; claims = []; name = ""; appleLink = false }
        }
    }
    var cleanToken: String { token.split(separator: "/").last.map(String.init) ?? token }
    var authentication: some View {
        Section("Shared group sign-in") {
            TextField("Email", text: $email).textInputAutocapitalization(.never).keyboardType(.emailAddress)
            SecureField("Password", text: $password)
            Button("Sign in") { store.run { _ = try await store.auth.signIn(withEmail: email, password: password) } }
            Button("Create account") { store.run { let result = try await store.auth.createUser(withEmail: email, password: password); try await result.user.sendEmailVerification() } }
            Button("Forgot password") { store.run { try await store.auth.sendPasswordReset(withEmail: email) } }
            Button("Continue with Google") { store.run { try await store.google() } }
            appleButton
        }
    }
    var appleButton: some View {
        SignInWithAppleButton(.signIn) { request in
            var random = [UInt8](repeating: 0, count: 32)
            guard SecRandomCopyBytes(kSecRandomDefault, random.count, &random) == errSecSuccess else { store.error = "Secure random generation failed"; nonce = nil; return }
            let raw = random.map { String(format: "%02x", $0) }.joined(); nonce = raw
            request.requestedScopes = [.email, .fullName]
            request.nonce = SHA256.hash(data: Data(raw.utf8)).map { String(format: "%02x", $0) }.joined()
        } onCompletion: { result in
            store.run {
                let authorization = try result.get()
                guard let apple = authorization.credential as? ASAuthorizationAppleIDCredential,
                      let data = apple.identityToken, let token = String(data: data, encoding: .utf8), let raw = nonce else { throw store.failure("Apple sign-in response missing") }
                let credential = OAuthProvider.appleCredential(withIDToken: token, rawNonce: raw, fullName: apple.fullName)
                if deletingApple {
                    guard let codeData = apple.authorizationCode, let code = String(data: codeData, encoding: .utf8) else { throw store.failure("Apple authorization code missing") }
                    _ = try await store.auth.currentUser?.reauthenticate(with: credential)
                    try await store.deleteAccount(appleAuthorizationCode: code); deletingApple = false
                } else if appleLink { _ = try await store.auth.currentUser?.link(with: credential) } else { _ = try await store.auth.signIn(with: credential) }
                nonce = nil
            }
        }.frame(height: 44)
    }
}
