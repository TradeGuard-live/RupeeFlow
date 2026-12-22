import Foundation
import FirebaseFirestore
import FirebaseAuth
import Security

extension CloudStore {
    func createGroup(name: String, type: String = "CUSTOM", gid: String = UUID().uuidString, member: String = UUID().uuidString) async throws -> String {
        let uid = try requiredUID()
        _ = try await transaction { [db, auth] tx, errorPointer in
            do {
                let ref = db.document("groups/\(gid)"), old = try tx.getDocument(ref)
                if old.exists {
                    guard old.get("leaderUid") as? String == uid else { throw NSError(domain: "Group belongs to another account", code: 1) }; return nil
                }
                tx.setData(["schemaVersion": 1, "name": name, "groupType": type, "syncMode": "SHARED", "leaderUid": uid, "memberIds": [member], "archived": false, "deleted": false, "version": 1, "operationId": UUID().uuidString, "updatedAt": FieldValue.serverTimestamp()], forDocument: ref)
                tx.setData(["schemaVersion": 1, "name": auth.currentUser?.displayName ?? "You", "uid": uid, "active": true, "inviteToken": NSNull()], forDocument: db.document("groups/\(gid)/members/\(member)"))
                tx.setData(["schemaVersion": 1, "memberId": member, "active": true, "inviteToken": NSNull()], forDocument: db.document("memberships/\(uid)/groups/\(gid)"))
            } catch { errorPointer?.pointee = error as NSError }; return nil
        }
        return gid
    }
    func addGuest(_ gid: String, name: String, member: String = UUID().uuidString) async throws {
        let uid = try requiredUID()
        _ = try await transaction { [db] tx, errorPointer in
            do {
                let ref = db.document("groups/\(gid)"), group = try tx.getDocument(ref)
                if try tx.getDocument(db.document("groups/\(gid)/members/\(member)")).exists { return nil }
                guard group.get("leaderUid") as? String == uid, let ids = group.get("memberIds") as? [String], ids.count < 50 else { throw NSError(domain: "Leader required or roster full", code: 1) }
                tx.updateData(["memberIds": ids + [member], "version": (group.get("version") as! NSNumber).int64Value + 1, "operationId": UUID().uuidString, "updatedAt": FieldValue.serverTimestamp()], forDocument: ref)
                tx.setData(["schemaVersion": 1, "name": name, "uid": NSNull(), "active": true, "inviteToken": NSNull()], forDocument: db.document("groups/\(gid)/members/\(member)"))
            } catch { errorPointer?.pointee = error as NSError }; return nil
        }
    }
    func updateGroup(_ gid: String, changes: [String: Any]) async throws {
        let uid = try requiredUID()
        _ = try await transaction { [db] tx, errorPointer in
            do {
                let ref = db.document("groups/\(gid)"), group = try tx.getDocument(ref)
                guard group.get("leaderUid") as? String == uid else { throw NSError(domain: "Leader required", code: 1) }
                var data = changes; data["version"] = (group.get("version") as! NSNumber).int64Value + 1; data["operationId"] = UUID().uuidString; data["updatedAt"] = FieldValue.serverTimestamp()
                tx.updateData(data, forDocument: ref)
            } catch { errorPointer?.pointee = error as NSError }; return nil
        }
    }
    func removeMember(_ gid: String, memberId: String) async throws {
        _ = try await transaction { [db] tx, errorPointer in
            do {
                let ref = db.document("groups/\(gid)/members/\(memberId)"), member = try tx.getDocument(ref)
                tx.updateData(["active": false], forDocument: ref)
                if let uid = member.get("uid") as? String { tx.updateData(["active": false], forDocument: db.document("memberships/\(uid)/groups/\(gid)")) }
            } catch { errorPointer?.pointee = error as NSError }; return nil
        }
    }
    func leave(_ gid: String) async throws {
        let uid = try requiredUID(), ref = db.document("memberships/\(uid)/groups/\(gid)")
        guard let mid = try await ref.getDocument(source: .server).get("memberId") as? String else { return }
        let batch = db.batch(); batch.updateData(["active": false], forDocument: ref)
        batch.updateData(["active": false], forDocument: db.document("groups/\(gid)/members/\(mid)")); try await batch.commit()
    }
    func leaveEligibleGroups() async throws {
        let uid = try requiredUID()
        for membership in try await db.collection("memberships/\(uid)/groups").whereField("active", isEqualTo: true).getDocuments(source: .server).documents {
            do { try await leave(membership.documentID) }
            catch { if (error as NSError).code != FirestoreErrorCode.permissionDenied.rawValue { throw error } }
        }
    }
    func invite(_ gid: String, memberId: String) async throws -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { throw failure("Random token generation failed") }
        let token = bytes.map { String(format: "%02x", $0) }.joined()
        try await db.document("invitations/\(token)").setData(["schemaVersion": 1, "groupId": gid, "memberId": memberId, "createdByUid": requiredUID(), "expiresAt": Timestamp(date: Date().addingTimeInterval(86400)), "usedByUid": NSNull(), "usedAt": NSNull()])
        return token
    }
    func claim(_ token: String) async throws {
        guard token.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil else { throw failure("Invalid invitation") }
        let uid = try requiredUID(), ref = db.document("invitations/\(token)/claims/\(uid)")
        _ = try await transaction { tx, errorPointer in
            do { if try !tx.getDocument(ref).exists { tx.setData(["schemaVersion": 1, "uid": uid, "status": "PENDING", "createdAt": FieldValue.serverTimestamp()], forDocument: ref) } }
            catch { errorPointer?.pointee = error as NSError }; return nil
        }
    }
    func claims(_ token: String) async throws -> [String] {
        try await db.collection("invitations/\(token)/claims").getDocuments(source: .server).documents.filter { $0.get("status") as? String == "PENDING" }.map(\.documentID)
    }
    func approve(_ token: String, claimant: String) async throws {
        _ = try await transaction { [db] tx, errorPointer in
            do {
                let invite = db.document("invitations/\(token)"), data = try tx.getDocument(invite)
                guard data.get("usedByUid") is NSNull, let gid = data.get("groupId") as? String, let mid = data.get("memberId") as? String else { throw NSError(domain: "Invitation already redeemed", code: 1) }
                let membership = db.document("memberships/\(claimant)/groups/\(gid)")
                guard try !tx.getDocument(membership).exists else { throw NSError(domain: "Account already has a member identity", code: 1) }
                tx.updateData(["usedByUid": claimant, "usedAt": FieldValue.serverTimestamp()], forDocument: invite)
                tx.updateData(["status": "APPROVED"], forDocument: db.document("invitations/\(token)/claims/\(claimant)"))
                tx.updateData(["uid": claimant, "inviteToken": token], forDocument: db.document("groups/\(gid)/members/\(mid)"))
                tx.setData(["schemaVersion": 1, "memberId": mid, "active": true, "inviteToken": token], forDocument: membership)
            } catch { errorPointer?.pointee = error as NSError }; return nil
        }
    }
}
