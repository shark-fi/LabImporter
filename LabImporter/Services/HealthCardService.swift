import CryptoKit
import Foundation
import LabImporterCore

/// Writes a report's results as a SMART Health Card, a signed file the user can add to Lab
/// Results in Apple Health: no app may write there itself. What the card says is shared
/// (LabImporterCore `HealthCard`); it's packed and signed here, on the device, with a key
/// that's thrown away, so Health lists the results as not verified.
enum HealthCardService {
    /// The entries a card can hold: with a LOINC code and a result.
    static func addableEntries(of report: LabReport) -> [LabReport.Entry] {
        SharedCore.start()
        let ids = Set(HealthCard.shared.addableEntries(report: report.shared).map(\.id))
        return report.entries.filter { ids.contains($0.id.uuidString) }
    }

    /// Whether a reference range says anything about the result: not for one in words.
    static func takesRange(_ entry: LabReport.Entry) -> Bool {
        HealthCard.shared.takesRange(entry: entry.shared)
    }

    /// Writes the card for a share sheet, whose dismissal removes it (`ExportFiles`).
    static func writeFile(report: LabReport, entries: Set<UUID>, name: String, birthDate: Date?, separate: Bool) throws -> URL {
        let card = try card(report: report, entries: entries, name: name, birthDate: birthDate, separate: separate)
        let url = try ExportFiles.url(named: "LabResults-\(report.date.sharedDate.description()).smart-health-card")
        try card.write(to: url, options: .atomic)
        return url
    }

    /// The file's contents: a compact JWS around the compressed payload. Health deletes what one holds
    /// only as a whole, so `separate` writes one for each result.
    static func card(
        report: LabReport, entries: Set<UUID>, name: String, birthDate: Date?, separate: Bool = false, issued: Date = .now
    ) throws -> Data {
        SharedCore.start()
        let person = personName(name)
        let chosen = report.entries.map(\.id).filter(entries.contains).map(\.uuidString)
        let shared = report.shared
        let payloads = (separate ? chosen.map { [$0] } : [chosen]).compactMap { ids in
            HealthCard.shared.payload(
                report: shared, entryIds: ids, givenNames: person.given, familyName: person.family,
                birthDate: birthDate?.sharedDate, issuedAt: Int64(issued.timeIntervalSince1970)
            )
        }
        guard !payloads.isEmpty else { throw CDAExportError.noExportableValues }

        let key = P256.Signing.PrivateKey()
        let cards = try payloads.map { try sign($0, with: key) }
        return try JSONEncoder().encode(["verifiableCredential": cards])
    }

    private static func sign(_ payload: String, with key: P256.Signing.PrivateKey) throws -> String {
        let header = #"{"zip":"DEF","alg":"ES256","kid":"\#(thumbprint(of: key.publicKey))"}"#
        // `.zlib` is raw DEFLATE here, without zlib's header: what "zip": "DEF" means.
        let packed = try (Data(payload.utf8) as NSData).compressed(using: .zlib) as Data
        let signed = "\(base64URL(Data(header.utf8))).\(base64URL(packed))"
        let signature = try key.signature(for: Data(signed.utf8)).rawRepresentation
        return "\(signed).\(base64URL(signature))"
    }

    /// Given and family names of "Jane Q. Roe"; a single word counts as the family name.
    static func personName(_ name: String) -> (given: [String], family: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = PersonNameComponentsFormatter().personNameComponents(from: trimmed)
        // A title or suffix has no place of its own in the card: it stays with the name it's printed beside.
        let given = [parts?.namePrefix, parts?.givenName, parts?.middleName].compactMap(\.self)
        guard let family = parts?.familyName, parts?.givenName != nil else { return ([], trimmed) }
        return (given, [family, parts?.nameSuffix].compactMap(\.self).joined(separator: " "))
    }

    /// The key's id (RFC 7638): SHA-256 over its public part, members in alphabetical order.
    private static func thumbprint(of key: P256.Signing.PublicKey) -> String {
        let point = key.rawRepresentation
        let json = #"{"crv":"P-256","kty":"EC","x":"\#(base64URL(point.prefix(32)))","y":"\#(base64URL(point.suffix(32)))"}"#
        return base64URL(Data(SHA256.hash(data: Data(json.utf8))))
    }

    private static func base64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}
