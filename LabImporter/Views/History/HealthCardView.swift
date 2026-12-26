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
                    Button("Continue") { share() }
                        .disabled(selected.isEmpty || trimmedName.isEmpty)
                        .accessibilityIdentifier("health-card-continue")
                }
            }
            .task { await suggestBirthDate() }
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
            Text("""
            Leave out results you've already added to Lab Results, or they appear twice. Health shows these as not verified \
            and can only delete them all together.
            """)
        }
    }

    private func row(_ entry: LabReport.Entry) -> some View {
        let isSelected = selected.contains(entry.id)
        return Button {
            if isSelected { selected.remove(entry.id) } else { selected.insert(entry.id) }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isSelected ? Color.accentColor : .textSecondary)
                    .accessibilityHidden(true)
                AdaptiveRow(spacing: 12) {
                    Text(entry.resolvedName)
                        .foregroundStyle(Color.primary)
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
            shareURL = IdentifiedURL(url: try HealthCardService.writeFile(report: report, entries: selected, name: trimmedName, birthDate: birthDate))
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
