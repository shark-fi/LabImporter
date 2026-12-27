import CryptoKit
import Foundation
import Testing
@testable import LabImporter

/// A health card must be exactly what the SMART Health Cards specification asks for, or Health refuses the file.
struct HealthCardTests {
    private struct Card: Decodable { let verifiableCredential: [String] }

    private func decode(_ text: Substring) throws -> Data {
        let base64 = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return try #require(Data(base64Encoded: base64 + String(repeating: "=", count: (4 - base64.count % 4) % 4)))
    }

    @Test func aCardIsASignedCompressedPayload() throws {
        let report = LabReport.sampleWithQualitative
        let entries = HealthCardService.addableEntries(of: report)
        #expect(!entries.isEmpty)
        let data = try HealthCardService.card(
            report: report, entries: Set(entries.map(\.id)), name: "Jane Q. Roe", birthDate: Fixtures.date(1980, 2, 3)
        )
        let parts = try #require(JSONDecoder().decode(Card.self, from: data).verifiableCredential.first).split(separator: ".")
        #expect(parts.count == 3)

        let header = try #require(JSONSerialization.jsonObject(with: decode(parts[0])) as? [String: String])
        #expect(header["zip"] == "DEF" && header["alg"] == "ES256")
        #expect(header["kid"]?.count == 43, "a SHA-256 thumbprint")
        #expect(try decode(parts[2]).count == 64, "r and s, not DER")

        let payload = try (decode(parts[1]) as NSData).decompressed(using: .zlib) as Data
        let json = try #require(JSONSerialization.jsonObject(with: payload) as? [String: Any])
        let subject = try #require((json["vc"] as? [String: Any])?["credentialSubject"] as? [String: Any])
        let resources = try #require((subject["fhirBundle"] as? [String: Any])?["entry"] as? [[String: Any]])
        #expect(resources.count == entries.count + 1)
        #expect((resources[0]["resource"] as? [String: Any])?["birthDate"] as? String == "1980-02-03")
    }

    @Test func separateRecordsHoldOneResultEach() throws {
        let report = LabReport.sampleWithQualitative
        let entries = HealthCardService.addableEntries(of: report)
        #expect(entries.count > 1)
        let data = try HealthCardService.card(
            report: report, entries: Set(entries.map(\.id)), name: "Jane Roe", birthDate: nil, separate: true
        )
        let cards = try JSONDecoder().decode(Card.self, from: data).verifiableCredential
        #expect(cards.count == entries.count)
        #expect(Set(cards.map { $0.prefix { $0 != "." } }).count == 1, "one key signs them all")
        let codes = try cards.map { card in
            let payload = try (decode(card.split(separator: ".")[1]) as NSData).decompressed(using: .zlib) as Data
            let json = try #require(JSONSerialization.jsonObject(with: payload) as? [String: Any])
            let subject = try #require((json["vc"] as? [String: Any])?["credentialSubject"] as? [String: Any])
            let resources = try #require((subject["fhirBundle"] as? [String: Any])?["entry"] as? [[String: Any]])
                .compactMap { $0["resource"] as? [String: Any] }
            #expect(resources.map { $0["resourceType"] as? String } == ["Patient", "Observation"])
            let coding = (resources[1]["code"] as? [String: Any])?["coding"] as? [[String: Any]]
            return try #require(coding?.first?["code"] as? String)
        }
        #expect(codes == entries.map(\.code))
    }

    @Test func nothingChosenMakesNoCard() {
        #expect(throws: CDAExportError.noExportableValues) {
            try HealthCardService.card(report: .sample, entries: [], name: "Jane Roe", birthDate: nil)
        }
    }

    @Test func namesAreSplit() {
        #expect(HealthCardService.personName(" Jane Roe ") == (["Jane"], "Roe"))
        // Whether a middle word is a second given name or part of the family name is the system's guess: none is lost.
        for name in ["Jane Quinn Roe", "Jane Q. Roe", "Ana de la Cruz", "Dr. Jane Roe Jr.", "Roe, Jane"] {
            let split = HealthCardService.personName(name)
            let words = { (text: String) in Set(text.replacingOccurrences(of: ",", with: "").components(separatedBy: " ")) }
            #expect(words((split.given + [split.family]).joined(separator: " ")) == words(name), "\(split)")
        }
        #expect(HealthCardService.personName("Roe") == ([], "Roe"))
    }
}
