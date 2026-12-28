import XCTest

/// Clicks through the app in demo mode (simulated Bluetooth link, scripted "Demo Contact").
///
/// Run on a simulator: `xcodebuild test -scheme iosApp -destination 'id=<simulator>'`.
/// These test screens, navigation and notifications. Like demo mode itself, they prove nothing
/// about the radio.
///
/// The database survives between runs, so every test sends a unique message and waits for the
/// answer to that message, instead of counting what is on screen.
final class DemoModeUITests: XCTestCase {

    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    /// The demo contact answers after ~2 s, "later" after ~12 s; leave room for a slow simulator.
    private let replyTimeout: TimeInterval = 15
    private let laterTimeout: TimeInterval = 30

    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launchArguments += ["-demo_mode", "YES", "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        allowNotificationsIfAsked()
        XCTAssertTrue(chatList.waitForExistence(timeout: 10), "conversation list did not appear")
    }

    /// On failure, log what was on screen: the xcresult has a screenshot, but the tree says
    /// what the test could actually see.
    override func record(_ issue: XCTIssue) {
        print("UI-TREE-ON-FAILURE: \(issue.compactDescription)\n\(app.debugDescription)\nUI-TREE-END")
        super.record(issue)
    }

    override func tearDownWithError() throws {
        app.terminate()
    }

    // MARK: - Tests

    /// New chat → Demo Contact → send → read receipt and reply.
    func testChatWithDemoContactAsClient() throws {
        openChatWithDemoContact()

        let text = "Hello \(token())"
        send(text)

        expectText("You said: \"\(text)\"", timeout: replyTimeout)
    }

    /// "long" → a reply spread over many frames arrives whole.
    func testLongReplyArrivesWhole() throws {
        openChatWithDemoContact()

        send("something long \(token())")

        // Ends with line 30, so the last frame made it too.
        let lastLine = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", "Line 30: Grüße aus dem Simulator"))
            .firstMatch
        XCTAssertTrue(lastLine.waitForExistence(timeout: replyTimeout), "long reply did not arrive whole")
    }

    /// Server Mode → the demo contact joins and greets; then answer it as the server.
    func testDemoContactJoinsServer() throws {
        app.buttons["Server Mode"].tap()
        tapIfExists(app.buttons["Start Server"])

        let client = connectedDemoClient()
        XCTAssertTrue(client.waitForExistence(timeout: replyTimeout), "demo contact did not join the server")

        client.tap()
        let text = "Server says hi \(token())"
        send(text)
        expectText("You said: \"\(text)\"", timeout: replyTimeout)

        // Leave the server stopped for the next test.
        leave(via: "Back", to: serverScreen)
        serverScreen.tap()
    }

    /// "later", then leave the chat: the answer arrives as a banner over the conversation list
    /// (the app is in the foreground), and tapping it opens the chat.
    ///
    /// Uses the server role: leaving a client chat means "Disconnect", which would drop the
    /// link before the answer comes. Leaving a server chat ("Back") keeps the client connected.
    func testNotificationInForegroundOpensChat() throws {
        app.buttons["Server Mode"].tap()
        tapIfExists(app.buttons["Start Server"])
        let client = connectedDemoClient()
        XCTAssertTrue(client.waitForExistence(timeout: replyTimeout), "demo contact did not join the server")
        client.tap()

        let text = "answer later \(token())"
        send(text)

        // Back to the list: notifications are suppressed only while that chat is on screen.
        // Leaving a server chat keeps the client connected.
        leave(via: "Back", to: serverScreen)
        leave(via: "Back", to: chatList)

        let banner = notificationBanner(containing: text)
        XCTAssertTrue(banner.waitForExistence(timeout: laterTimeout), "no notification for the late answer")
        banner.tap()

        expectText("Sorry for the wait. You asked me to answer later: \"\(text)\"", timeout: 5)
        XCTAssertTrue(app.buttons["Send"].exists, "the notification did not open the chat")

        // The tap opens whichever chat owns the conversation: a server chat ("Back") or a
        // client chat ("Disconnect").
        leave(via: app.buttons["Back"].exists ? "Back" : "Disconnect", to: chatList)
        app.buttons["Server Mode"].firstMatch.tap()
        XCTAssertTrue(serverScreen.waitForExistence(timeout: 5))
        serverScreen.tap()
    }

    /// "later", then send the app to the background: a notification still arrives and opens the
    /// chat. Fails if iOS suspends the app before the answer, which is useful to know too.
    func testNotificationInBackgroundOpensChat() throws {
        openChatWithDemoContact()
        let text = "background later \(token())"
        send(text)

        XCUIDevice.shared.press(.home)

        let banner = notificationBanner(containing: text)
        XCTAssertTrue(
            banner.waitForExistence(timeout: laterTimeout),
            "no notification while in the background (was the app suspended?)"
        )
        banner.tap()

        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 10))
        expectText("Sorry for the wait. You asked me to answer later: \"\(text)\"", timeout: 5)
    }

    /// E4: a reply typed into the notification goes out without opening the app, and is in
    /// the chat, sent, when the app comes back.
    func testReplyFromNotification() throws {
        openChatWithDemoContact()
        let text = "reply later \(token())"
        send(text)

        XCUIDevice.shared.press(.home)

        let banner = notificationBanner(containing: text)
        XCTAssertTrue(banner.waitForExistence(timeout: laterTimeout), "no notification to reply to")
        // Pulled down, not held: a synthesized long press reaches the banner on the simulator but
        // does not expand it. By position, because looking the banner up again for the gesture
        // can outlast it.
        let frame = banner.frame
        let start = springboard.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: frame.midX, dy: frame.midY))
        start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: 250)))
        // Reply is the only action, so iOS opens its text field at once, without a Reply button.
        XCTAssertTrue(
            springboard.buttons["Send"].waitForExistence(timeout: 10),
            app.state == .runningForeground
                ? "the drag was taken as a tap and opened the app"
                : "the notification did not open its reply field"
        )

        let reply = "on my way \(token())"
        springboard.typeText(reply)
        let sendReply = springboard.buttons["Send"]
        XCTAssertTrue(sendReply.waitForExistence(timeout: 5), "no Send in the reply field")
        sendReply.tap()

        app.activate()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 10))
        // The bubble's label ends in its status: sent, not queued or failed.
        let sent = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS %@ AND (label CONTAINS %@ OR label CONTAINS %@)", reply, "Sent", "Read"
        )).firstMatch
        XCTAssertTrue(sent.waitForExistence(timeout: 10), "the reply is not in the chat as sent")
    }

    /// iPad: the list stays beside the open chat, marks it as selected, and the right pane
    /// empties again when the chat is left.
    func testTwoPaneKeepsListBesideChat() throws {
        try XCTSkipUnless(isTwoPane, "two panes only on wide screens")
        openChatWithDemoContact()
        // The list shows conversations with a message in them; on an empty database (a fresh
        // simulator, or after testExportAndRemoveIdentity) this chat has none yet.
        send("Beside the list \(token())")

        XCTAssertTrue(app.staticTexts["Chats"].exists, "the list left the screen when the chat opened")
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Demo Contact")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5), "no list row for the open chat")
        XCTAssertTrue(row.isSelected, "the open chat is not marked in the list")

        // Opened from the picker, so leaving returns there first, as on a phone; one more
        // Back empties the right pane.
        leave(via: "Disconnect", to: app.staticTexts["New chat"])
        leave(via: "Back", to: chatList)
        XCTAssertTrue(app.staticTexts["Chats"].exists)
    }

    // MARK: - Text fields with the keyboard up

    // The app no longer lets iOS move the window for the keyboard (onFocusBehavior =
    // DoNothing; the chat makes room itself). These check that the other fields stay usable.

    /// Contacts → a contact → Rename: field, Save and Cancel stay reachable while typing.
    /// Cancels, so the demo contact keeps its name for the other tests.
    func testRenameDialogUsableWithKeyboard() throws {
        ensureDemoContactKnown()
        app.buttons["Contacts"].firstMatch.tap()

        let row = contactRow("Demo Contact")
        XCTAssertTrue(row.waitForExistence(timeout: 5), "no contact row")
        row.tap()
        let rename = app.buttons["Rename"].firstMatch
        XCTAssertTrue(rename.waitForExistence(timeout: 5), "no row menu")
        rename.tap()

        let field = app.textViews.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5), "no name field")
        field.tap()
        field.typeText("x")
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "no keyboard")

        assertAboveKeyboard(field, "the name field")
        assertAboveKeyboard(app.buttons["Save"], "Save")
        assertAboveKeyboard(app.buttons["Cancel"], "Cancel")
        app.buttons["Cancel"].tap()
        XCTAssertTrue(contactRow("Demo Contact").waitForExistence(timeout: 5), "the rename was not cancelled")
    }

    /// Contacts → search: the match stays visible and tappable above the keyboard.
    func testContactSearchUsableWithKeyboard() throws {
        ensureDemoContactKnown()
        app.buttons["Contacts"].firstMatch.tap()

        let search = app.textViews.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5), "no search field")
        search.tap()
        search.typeText("Demo")
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "no keyboard")

        let row = contactRow("Demo Contact")
        XCTAssertTrue(row.waitForExistence(timeout: 5), "search did not find the demo contact")
        assertAboveKeyboard(row, "the matching contact")
        XCTAssertTrue(app.buttons["Back"].firstMatch.isHittable, "Back is off screen while typing")
    }

    /// Settings → display name: the field and Back stay reachable while the keyboard is up.
    /// Does not type, so the stored name is unchanged.
    func testSettingsFieldUsableWithKeyboard() throws {
        app.buttons["Settings"].firstMatch.tap()

        let field = app.textViews.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5), "no display name field")
        field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "no keyboard")

        assertAboveKeyboard(field, "the display name field")
        XCTAssertTrue(app.buttons["Back"].firstMatch.isHittable, "Back is off screen while typing")
        leave(via: "Back", to: chatList)
    }

    /// Chat: Send keeps the keyboard up (it is a tap on something); a tap on a message
    /// (on the page) puts it away. iOS has no other way to dismiss it.
    func testTapOnChatDismissesKeyboard() throws {
        openChatWithDemoContact()
        let text = "Tap away \(token())"
        send(text)

        // Send keeps the field focused: the next message is typed straight away, without
        // tapping the field again.
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: app.keyboards.firstMatch)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 1.5), .timedOut, "Send put the keyboard away")
        let next = "Right after \(token())"
        app.typeText(next)
        app.buttons["Send"].tap()
        expectText(next, timeout: 5)
        XCTAssertTrue(app.keyboards.firstMatch.exists, "Send put the keyboard away")

        app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", text))
            .firstMatch
            .tap()
        expectNoKeyboard()
    }

    /// Settings: a tap on the title puts the keyboard away, and the field keeps the text.
    func testTapOnSettingsDismissesKeyboard() throws {
        app.buttons["Settings"].firstMatch.tap()
        let field = app.textViews.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5), "no display name field")
        field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "no keyboard")

        app.staticTexts["Settings"].firstMatch.tap()
        expectNoKeyboard()
        leave(via: "Back", to: chatList)
    }

    // MARK: - Export (M5)

    /// The export really derives its key on iOS, the share sheet opens (on an iPad as a
    /// popover, which throws without an anchor), and backing out of it is not an export: the
    /// offer to delete the key must not appear. Then a saved file is one, and removing the
    /// identity leaves nothing but the request to start over.
    func testExportAndRemoveIdentity() throws {
        let removeButton = app.buttons["Remove this identity from this phone"]
        app.buttons["Settings"].firstMatch.tap()
        let move = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Move to a new phone")).firstMatch
        XCTAssertTrue(move.waitForExistence(timeout: 5), "no entry for moving to a new phone")
        move.tap()
        for label in ["Passphrase", "Passphrase again"] { typePassphrase(into: label) }
        // Puts the keyboard away.
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Export")).firstMatch.tap()

        openShareSheet()
        dismissShareSheet()
        XCTAssertFalse(removeButton.waitForExistence(timeout: 3), "a cancelled share counted as an export")

        openShareSheet()
        let saveToFiles = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label IN %@", ["Save to Files", "In Dateien sichern"])).firstMatch
        XCTAssertTrue(saveToFiles.waitForExistence(timeout: 10), "no Save to Files in the share sheet")
        saveToFiles.tap()
        let save = app.buttons.matching(NSPredicate(format: "label IN %@", ["Save", "Sichern"])).firstMatch
        XCTAssertTrue(save.waitForExistence(timeout: 20), "the Files picker did not open")
        save.tap()
        let replace = app.buttons.matching(NSPredicate(format: "label IN %@", ["Replace", "Ersetzen"])).firstMatch
        if replace.waitForExistence(timeout: 3) { replace.tap() }

        XCTAssertTrue(removeButton.waitForExistence(timeout: 10), "a saved file did not count as an export")
        if !removeButton.isHittable { app.swipeUp() }
        removeButton.tap()
        let confirm = app.buttons["Remove"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5), "removal was not confirmed first")
        confirm.tap()

        expectText("Close Bluechat completely", timeout: 10)
        XCTAssertFalse(app.buttons["Back"].exists, "there is a way back into the app")
        XCTAssertFalse(app.buttons["Settings"].exists, "the chat list is still there")

        app.terminate()
        app.launch()
        XCTAssertTrue(chatList.waitForExistence(timeout: 10), "the app did not start over")
    }

    private func typePassphrase(into label: String) {
        let field = app.textViews
            .matching(NSPredicate(format: "label == %@ OR label BEGINSWITH %@", label, label + ","))
            .firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5), "no field: \(label)")
        field.tap()
        field.typeText("a-long-enough-passphrase")
    }

    /// Slow on purpose: the key derivation runs first.
    private func openShareSheet() {
        let export = app.buttons["Export…"]
        XCTAssertTrue(export.waitForExistence(timeout: 5), "no Export button")
        export.tap()
        XCTAssertTrue(shareSheet.waitForExistence(timeout: 30), "the share sheet did not open")
    }

    /// The sheet runs outside the app, so like the notification alert it speaks the
    /// simulator's language, not the app's.
    private var shareSheet: XCUIElement { app.otherElements["ActivityListView"].firstMatch }

    private func dismissShareSheet() {
        let close = app.buttons.matching(NSPredicate(format: "label IN %@", ["Close", "Schließen", "header.closeButton"])).firstMatch
        if !isTwoPane, close.waitForExistence(timeout: 3) {
            close.tap()
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.5)).tap()
        }
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: shareSheet)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 10), .completed, "the share sheet stayed up")
    }

    // MARK: - Steps

    /// The contacts screen needs the demo contact, which exists once a chat with it has run.
    /// A fresh simulator has none, so connect once and leave.
    private func ensureDemoContactKnown() {
        app.buttons["Contacts"].firstMatch.tap()
        let known = contactRow("Demo Contact").waitForExistence(timeout: 3)
        leave(via: "Back", to: chatList)
        if known { return }
        openChatWithDemoContact()
        leave(via: "Disconnect", to: app.staticTexts["New chat"]) // back to the picker
        leave(via: "Back", to: chatList)
    }

    private func expectNoKeyboard() {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: app.keyboards.firstMatch)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 5), .completed, "the keyboard stayed up")
    }

    /// Tappable and entirely above the keyboard: isHittable alone does not promise the
    /// keyboard is not covering part of it.
    private func assertAboveKeyboard(_ element: XCUIElement, _ name: String) {
        let keyboard = app.keyboards.firstMatch
        XCTAssertTrue(element.isHittable, "\(name) cannot be tapped")
        XCTAssertLessThanOrEqual(
            element.frame.maxY, keyboard.frame.minY,
            "\(name) reaches under the keyboard (\(element.frame) vs \(keyboard.frame))"
        )
    }

    /// A row in Contacts (not the chat list beside it on an iPad).
    private func contactRow(_ name: String) -> XCUIElement {
        app.buttons
            .matching(NSPredicate(format: "identifier == %@ AND label CONTAINS %@", "contactRow", name))
            .firstMatch
    }

    private func openChatWithDemoContact() {
        // The floating button's label is its text; the icon is decorative.
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "New chat")).firstMatch.tap()
        tapIfExists(app.buttons["Start Scan"])

        // A picker row ("pickerRow"): on an iPad the chat list beside it shows the same name,
        // and tapping that opens the existing conversation instead. The contact may be listed
        // twice in the picker (favourite and nearby); either opens the same chat.
        let contact = app.buttons
            .matching(NSPredicate(format: "identifier == %@ AND label BEGINSWITH %@", "pickerRow", "Demo Contact"))
            .firstMatch
        // 20 s, not 10: the first test after installing a build with a new schema starts with
        // a wiped database and a cold app, and once missed the demo contact at 10 s (M2 run).
        XCTAssertTrue(contact.waitForExistence(timeout: 20), "scan did not find the demo contact")
        contact.tap()

        XCTAssertTrue(app.buttons["Send"].waitForExistence(timeout: 10), "chat did not open")
        let connected = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label == %@", "Disconnect")).firstMatch
        XCTAssertTrue(connected.waitForExistence(timeout: 10))
    }

    /// The row in Server Mode's client list, under the name the client announced.
    private func connectedDemoClient() -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Demo Contact")).firstMatch
    }

    private func send(_ text: String) {
        // Compose's multi-line TextField shows up as a text view.
        let field = app.textViews["Message"].exists ? app.textViews["Message"] : app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5), "no message field")
        field.tap()
        field.typeText(text)
        // Send is disabled while the field is empty, and Compose enables it only on its next
        // frame: a tap right after typing could land on the still-disabled button and do
        // nothing (seen on the iPhone simulator, with the text left in the field).
        let sendButton = app.buttons["Send"]
        let ready = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "isEnabled == true AND isHittable == true"), object: sendButton)
        XCTAssertEqual(XCTWaiter().wait(for: [ready], timeout: 5), .completed, "Send never became tappable")
        sendButton.tap()
        expectText(text, timeout: 5)
    }

    /// Taps a top-left button ("Back", or "Disconnect" in chats) and waits until `next` shows,
    /// so the following step does not run against a screen that is still animating away.
    private func leave(via label: String, to next: XCUIElement) {
        let button = app.buttons[label].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 5), "no \(label) button")
        // Exists is not enough: right after a screen change the button can still be partly
        // off screen, and the tap fails ("not hittable").
        let hittable = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isHittable == true"), object: button)
        XCTAssertEqual(XCTWaiter().wait(for: [hittable], timeout: 5), .completed, "\(label) never became tappable")
        button.tap()
        XCTAssertTrue(next.waitForExistence(timeout: 5), "\(label) did not lead to \(next)")
    }

    /// On an iPhone the list is a screen of its own. On an iPad it is always on the left, so
    /// "back at the list" means the right pane has nothing open.
    private var chatList: XCUIElement {
        // Matched by label: a heading reaches iOS as "Other", not as static text.
        isTwoPane
            ? app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "No chat open")).firstMatch
            : app.staticTexts["Chats"]
    }

    /// Every iPad width the simulators offer is past the app's 700 pt two-pane threshold.
    private var isTwoPane: Bool { UIDevice.current.userInterfaceIdiom == .pad }
    private var serverScreen: XCUIElement { app.buttons["Stop Server"] }

    /// A message bubble is one accessibility element whose label is the whole sentence
    /// ("You, 10:42: Hello. Read."), so this looks for the text inside a label.
    private func expectText(_ text: String, timeout: TimeInterval) {
        let element = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
        XCTAssertTrue(element.waitForExistence(timeout: timeout), "did not see: \(text)")
    }

    private func notificationBanner(containing text: String) -> XCUIElement {
        springboard.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    private func tapIfExists(_ element: XCUIElement, timeout: TimeInterval = 2) {
        if element.waitForExistence(timeout: timeout), element.isEnabled {
            element.tap()
        }
    }

    /// The first launch asks for notification permission. The alert belongs to SpringBoard and
    /// speaks the simulator's language, not the app's.
    private func allowNotificationsIfAsked() {
        for label in ["Allow", "Erlauben"] {
            let button = springboard.alerts.buttons[label]
            if button.waitForExistence(timeout: 3) {
                button.tap()
                return
            }
        }
    }

    private func token() -> String {
        String(UUID().uuidString.prefix(8))
    }
}
