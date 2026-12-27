import XCTest

/// Walks the main screens with sample data (DEBUG `--ss` screenshot mode, which
/// also bypasses the Apple Intelligence check that a simulator can't pass).
final class FlowTests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    private func launch(screen: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--ss"] + (screen.map { ["--ss-screen", $0] } ?? [])
        app.launch()
        return app
    }

    func testDashboardShowsTheSampleReports() {
        let app = launch()
        XCTAssertTrue(app.navigationBars["Lab Results"].waitForExistence(timeout: 30))
    }

    func testSettingsOfferTheTransferBetweenIPhoneAndAndroid() {
        let app = launch(screen: "settings")
        let importButton = app.buttons["Import Reports"]
        XCTAssertTrue(importButton.waitForExistence(timeout: 30))
        XCTAssertTrue(importButton.isEnabled)
        let exportButton = app.buttons["Export All Reports"]
        XCTAssertTrue(exportButton.exists)
        XCTAssertTrue(exportButton.isEnabled, "There are reports to export")
    }

    private func launch(data: String, screen: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--ss", "--ss-data", data] + (screen.map { ["--ss-screen", $0] } ?? [])
        app.launch()
        return app
    }

    func testAFailedLoadIsSaidInsteadOfLookingLikeNoReports() {
        let app = launch(data: "load-failed")
        XCTAssertTrue(app.staticTexts["Couldn't Load Your Reports"].waitForExistence(timeout: 30))
        XCTAssertFalse(app.staticTexts["IMPORT REPORT"].exists, "The first-run screen would say the reports are gone")
        XCTAssertFalse(app.navigationBars["Lab Results"].exists)

        app.buttons["Try Again"].tap()

        XCTAssertTrue(app.navigationBars["Lab Results"].waitForExistence(timeout: 15))
        XCTAssertFalse(app.staticTexts["Couldn't Load Your Reports"].exists)
    }

    func testAFailedLoadStaysAboveTheReportsOnScreenUntilARetryWorks() {
        let app = launch(data: "load-failed-stale")
        XCTAssertTrue(app.navigationBars["Lab Results"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.staticTexts["Couldn't Load Your Reports"].exists)

        app.buttons["Try Again"].tap()

        XCTAssertTrue(app.staticTexts["Couldn't Load Your Reports"].waitForNonExistence(timeout: 5))
    }

    func testAFailedLoadInHistoryIsNotAnEmptyList() {
        let app = launch(data: "load-failed-history", screen: "history")
        XCTAssertTrue(app.staticTexts["Couldn't Load Your Reports"].waitForExistence(timeout: 60))
        XCTAssertFalse(app.staticTexts["No Reports Yet"].exists)

        app.buttons["Try Again"].tap()

        XCTAssertTrue(app.staticTexts["Couldn't Load Your Reports"].waitForNonExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["No Reports Yet"].exists, "The reports came back")
    }

    func testReportsFromANewerVersionAskForAnUpdateEvenWithNothingElseToShow() {
        let app = launch(data: "newer-reports-only")
        XCTAssertTrue(app.staticTexts["Update LabImporter to See All Reports"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.staticTexts["IMPORT REPORT"].exists, "A new report can still be imported")
    }

    func testReportsFromANewerVersionAskForAnUpdateAboveTheOthers() {
        let app = launch(data: "newer-reports")
        XCTAssertTrue(app.navigationBars["Lab Results"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.staticTexts["Update LabImporter to See All Reports"].exists)
        XCTAssertTrue(app.staticTexts["Some Reports Can't Be Read"].exists)
    }

    /// A saved report's results go to the share sheet as a health card, for the ones chosen and with a name.
    func testAReportsResultsCanBeAddedToLabResults() {
        let app = XCUIApplication()
        app.launchArguments = ["--ss", "--ss-screen", "history"]
        app.launch()
        let report = app.buttons["history-report"].firstMatch
        XCTAssertTrue(report.waitForExistence(timeout: 30))
        report.tap()
        let more = app.buttons["More"].firstMatch
        XCTAssertTrue(more.waitForExistence(timeout: 15))
        more.tap()
        app.buttons["Add to Lab Results"].firstMatch.tap()

        let next = app.buttons["health-card-continue"].firstMatch
        XCTAssertTrue(next.waitForExistence(timeout: 15))
        waitUntilSettled(app)
        let screen = XCTAttachment(screenshot: app.screenshot())
        screen.name = "health-card"
        screen.lifetime = .keepAlways
        add(screen)
        XCTAssertTrue(next.isEnabled, "Every value is chosen, and the report has a name")
        let ruler = app.buttons["health-card-range"].firstMatch
        ruler.tap()
        app.textFields["Low"].typeText("1")
        app.textFields["High"].tap()
        app.textFields["High"].typeText("99")
        app.alerts.buttons["Save"].tap()
        let range = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Reference range 1–99'")).firstMatch
        XCTAssertTrue(range.waitForExistence(timeout: 10), "The range just set is shown with its result")
        let ranged = XCTAttachment(screenshot: app.screenshot())
        ranged.name = "health-card-range"
        ranged.lifetime = .keepAlways
        add(ranged)
        ruler.tap()
        app.alerts.buttons["Reset to Default"].tap()
        app.buttons["Deselect All"].tap()
        XCTAssertFalse(next.isEnabled, "Nothing to add")
        app.buttons["Select All"].tap()
        XCTAssertEqual(app.switches["health-card-separate"].firstMatch.value as? String, "0", "Off until asked for")
        next.tap()
        let missing = app.alerts["Missing Reference Ranges"]
        XCTAssertTrue(missing.waitForExistence(timeout: 10), "Results without a range are pointed out first")
        let asked = XCTAttachment(screenshot: app.screenshot())
        asked.name = "health-card-missing-ranges"
        asked.lifetime = .keepAlways
        add(asked)
        missing.buttons["Go Back"].tap()
        XCTAssertFalse(app.otherElements["ActivityListView"].waitForExistence(timeout: 2), "Going back shares nothing")
        next.tap()
        missing.buttons["Continue Anyway"].tap()
        XCTAssertTrue(app.otherElements["ActivityListView"].waitForExistence(timeout: 20), "The share sheet has the file")
    }

    func testTrendsOfferEveryTimeWindow() {
        let app = launch(screen: "trends")
        for window in ["3M", "6M", "1Y", "All"] {
            XCTAssertTrue(app.buttons[window].waitForExistence(timeout: 30), window)
        }
    }
}
