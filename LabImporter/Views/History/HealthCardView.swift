import SwiftUI

/// Chooses which of a report's results go into a health card, then hands the file to the share
/// sheet, where the user picks Health and confirms. Apple Health adds them to Lab Results.
struct HealthCardView: View {
    let report: LabReport

    @Environment(\.dismiss) private var dismiss
    @State private var selected: Set<UUID>
    @State private var name: String
    @State private var birthDate: Date?
    @State private var shareURL: IdentifiedURL?
    @State private var errorMessage: String?
    @AppStorage("labDisplayPrefs") private var prefs = LabDisplayPreferences()
    @AppStorage("healthCardSeparate") private var separate = false
    @State private var confirmsMissingRanges = false
    @State private var rangingEntry: LabReport.Entry?
    @State private var rangeLowDraft = ""
    @State private var rangeHighDraft = ""

    private let entries: [LabReport.Entry]

    init(report: LabReport, defaults: UserDefaults = .standard) {
        self.report = report
        entries = HealthCardService.addableEntries(of: report)
            .sorted { $0.resolvedName.localizedCaseInsensitiveCompare($1.resolvedName) == .orderedAscending }
        let interval = defaults.double(forKey: "patientBirthdateInterval")
        _selected = State(initialValue: Set(entries.map(\.id)))
        _name = State(initialValue: report.patientName.isEmpty ? defaults.string(forKey: "patientName") ?? "" : report.patientName)
        _birthDate = State(initialValue: interval == 0 ? nil : Date(timeIntervalSinceReferenceDate: interval))
    }

    var body: some View {
        NavigationStack {
            List {
                patientSection
                separateSection
                valuesSection
            }
            .readableListText()
            .navigationTitle("Lab Results")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Continue") {
                        if missingRanges == 0 { share() } else { confirmsMissingRanges = true }
                    }
                        .disabled(selected.isEmpty || trimmedName.isEmpty)
                        .accessibilityIdentifier("health-card-continue")
                }
            }
            .task { await suggestBirthDate() }
            .referenceRangeAlert(
                code: Binding(get: { rangingEntry?.code }, set: { if $0 == nil { rangingEntry = nil } }),
                low: $rangeLowDraft, high: $rangeHighDraft, unit: rangingEntry?.unit ?? "", prefs: $prefs
            )
            .alert("Missing Reference Ranges", isPresented: $confirmsMissingRanges) {
                Button("Go Back", role: .cancel) {}
                Button("Continue Anyway") { share() }
            } message: {
                Text("""
                Selected results without a reference range: \(missingRanges). Health can't tell whether they're in range, and its \
                summaries may not count them. To add a range, go back and tap the ruler.
                """)
            }
            .alert("Export Error", isPresented: .constant(errorMessage != nil)) {
                Button("OK") { errorMessage = nil }
            } message: {
                Text(errorMessage ?? "")
            }
            .sheet(item: $shareURL, onDismiss: { ExportFiles.removeAll() }, content: { item in
                PDFShareSheet(url: item.url)
            })
        }
    }

    private var patientSection: some View {
        Section {
            TextField("Patient", text: $name)
                .autocorrectionDisabled()
                .textContentType(.name)
            if let birthDate {
                DatePicker(
                    "Birthday", selection: Binding(get: { birthDate }, set: { self.birthDate = $0 }), in: ...Date.now, displayedComponents: .date
                )
            }
        } header: {
            Text("Patient")
        } footer: {
            Text("In the next window, choose Health and confirm there. Health saves your name and date of birth with the results.")
        }
    }

    private var separateSection: some View {
        Section {
            Toggle("Separate Records", isOn: $separate)
                .accessibilityIdentifier("health-card-separate")
        } footer: {
            Text("When this is on, you can delete each result on its own in Health. When it's off, deleting one deletes them all.")
        }
    }

    private var valuesSection: some View {
        Section {
            Button(selected.count == entries.count ? "Deselect All" : "Select All") {
                selected = selected.count == entries.count ? [] : Set(entries.map(\.id))
            }
            ForEach(entries) { entry in
                row(entry)
            }
        } header: {
            Text("\(selected.count) of \(entries.count) selected")
        } footer: {
            VStack(alignment: .leading, spacing: 8) {
                Text("Leave out results you've already added to Lab Results, or they appear twice. Health shows these as not verified.")
                Text("Some of Health's summaries need a reference range. Tap the ruler to enter the one your lab gives for that test.")
            }
        }
    }

    private func row(_ entry: LabReport.Entry) -> some View {
        HStack(spacing: 12) {
            selectionButton(entry)
            if HealthCardService.takesRange(entry) { rangeButton(entry) }
        }
    }

    private func rangeButton(_ entry: LabReport.Entry) -> some View {
        let range = prefs.referenceRange(for: entry.code)
        return Button {
            rangeLowDraft = range?.low.map(Self.fieldText) ?? ""
            rangeHighDraft = range?.high.map(Self.fieldText) ?? ""
            rangingEntry = entry
        } label: {
            Image(systemName: "ruler")
                .foregroundStyle(range == nil ? Color.textSecondary : .accentColor)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .accessibilityLabel(Text(verbatim: "\(String(localized: "Set Reference Range")), \(entry.resolvedName)"))
        .accessibilityIdentifier("health-card-range")
    }

    private static func fieldText(_ value: Double) -> String {
        value == value.rounded() ? String(format: "%.0f", value) : String(value)
    }

    private func selectionButton(_ entry: LabReport.Entry) -> some View {
        let isSelected = selected.contains(entry.id)
        return Button {
            if isSelected { selected.remove(entry.id) } else { selected.insert(entry.id) }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isSelected ? Color.accentColor : .textSecondary)
                    .accessibilityHidden(true)
                AdaptiveRow(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(entry.resolvedName)
                            .foregroundStyle(Color.primary)
                        if HealthCardService.takesRange(entry), let range = prefs.referenceRange(for: entry.code) {
                            Text("Reference range \(range.formatted(unit: entry.unit))")
                                .font(.footnote)
                                .foregroundStyle(.textSecondary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Text(verbatim: "\(entry.displayValue) \(entry.unit)".trimmingCharacters(in: .whitespaces))
                        .font(.body.monospacedDigit())
                        .foregroundStyle(.textSecondary)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    /// Chosen results Health can't classify: a range would say something about them, but none is set.
    private var missingRanges: Int {
        entries.count { selected.contains($0.id) && HealthCardService.takesRange($0) && prefs.referenceRange(for: $0.code) == nil }
    }

    private var trimmedName: String {
        name.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Health's own birthday where Review never set one.
    private func suggestBirthDate() async {
        guard birthDate == nil, !ScreenshotMode.isActive else { return }
        // Not shared or never set: the card goes without a birthday.
        birthDate = try? await HealthKitService.shared.readPatientCharacteristics().dateOfBirth
    }

    private func share() {
        do {
            shareURL = IdentifiedURL(url: try HealthCardService.writeFile(
                report: report, entries: selected, name: trimmedName, birthDate: birthDate, separate: separate
            ))
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}

// MARK: - Previews

#if DEBUG
#Preview("Values") {
    HealthCardView(report: .sampleWithQualitative)
}

#Preview("Dark") {
    HealthCardView(report: .sampleWithQualitative)
        .preferredColorScheme(.dark)
}

#Preview("Separate Records with Reference Ranges") {
    let defaults = UserDefaults(suiteName: "HealthCardPreview") ?? .standard
    var prefs = LabDisplayPreferences()
    LabReport.sample.entries.prefix(3).forEach { prefs.setReferenceRange(ReferenceRange(low: 1, high: 150), for: $0.code) }
    defaults.set(prefs.rawValue, forKey: "labDisplayPrefs")
    defaults.set(true, forKey: "healthCardSeparate")
    return HealthCardView(report: .sample)
        .defaultAppStorage(defaults)
}

#Preview("One Value") {
    HealthCardView(report: .soleValueReport())
}

#Preview("Largest Text") {
    HealthCardView(report: .sample)
        .dynamicTypeSize(.accessibility5)
}

#Preview("Right to Left") {
    HealthCardView(report: .sample)
        .environment(\.layoutDirection, .rightToLeft)
}
#endif
