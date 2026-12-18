import Foundation
import Security
import dnssd

/// Lets a paired tablet find this Mac on the local network while the library listens for it.
///
/// One `_folio._tcp` service is advertised on the library process's port. Its name is a random identifier made once
/// per profile ("Folio-3F9A2C"), never the computer's or the person's name, a path, a title or a secret, and its only
/// TXT entry is the protocol version. Finding the service grants nothing: the tablet still checks the pinned
/// certificate and its credential before anything is exchanged.
///
/// The advertisement ends when the link stops or pauses, when the library process ends and when the app quits. If the
/// app itself ends abruptly the system withdraws it, because a registration lives only as long as its connection.
@MainActor final class Nearby {
    static let type = "_folio._tcp"
    private var service: DNSServiceRef?
    private(set) var advertised: (name: String, port: Int)?
    private let preferences: UserDefaults

    init(preferences: UserDefaults) { self.preferences = preferences }

    /// The opaque name in use. A new one is made each time advertising starts, so the name cannot be used
    /// to follow this Mac from one network or day to the next. The tablet knows its Mac by its certificate.
    private(set) var name = Nearby.makeName()
    static func makeName() -> String {
        var bytes = [UInt8](repeating: 0, count: 3)
        if SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) != errSecSuccess { bytes = (0..<3).map { _ in UInt8.random(in: 0...255) } }
        return "Folio-" + bytes.map { String(format: "%02X", $0) }.joined()
    }
    static func isOpaque(_ name: String) -> Bool {
        let rest = name.utf8.dropFirst(6)
        return name.hasPrefix("Folio-") && rest.count == 6 && rest.allSatisfy { (48...57).contains($0) || (65...70).contains($0) }
    }
    /// The only TXT entry: the protocol version, as a length-prefixed string.
    static let record: [UInt8] = { let entry = Array("v=1".utf8); return [UInt8(entry.count)] + entry }()

    /// Follows the library's status: advertise while it listens and is not paused, stop otherwise.
    func follow(_ status: SyncStatus?) {
        guard let status, status.advertises, let port = status.port else { stop(); return }
        if let a = advertised, a.port == port { return }
        stop()
        preferences.removeObject(forKey: "nearbyName") // earlier builds kept one name for good
        name = Nearby.makeName()
        let name = name
        var ref: DNSServiceRef?
        let error = Nearby.record.withUnsafeBufferPointer { txt in
            DNSServiceRegister(&ref, 0, 0, name, Nearby.type, nil, nil, UInt16(port).bigEndian, UInt16(txt.count), txt.baseAddress, { _, _, _, _, _, _, _ in }, nil)
        }
        guard error == kDNSServiceErr_NoError, let ref else { return }
        DNSServiceSetDispatchQueue(ref, .main)
        service = ref; advertised = (name, port)
    }

    func stop() {
        if let service { DNSServiceRefDeallocate(service) }
        service = nil; advertised = nil
    }
}
