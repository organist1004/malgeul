import AppKit

/// Native AppKit window for syncing and viewing server-shared CustomWords (`/api/v1/words`).
/// The server applies all corrections and prompt hints; this window only displays and syncs them.
final class CustomWordsWindowController: NSWindowController, NSTableViewDataSource, NSTableViewDelegate {
    private let settings = AppSettings.shared
    private let store = CustomWordsStore.shared

    private let subtitleLabel = NSTextField(labelWithString: "")
    private let statusLabel = NSTextField(labelWithString: "")
    private let refreshButton = NSButton(title: "", target: nil, action: nil)
    private let tabView = NSTabView()

    // Corrections tab
    private let corrFromField = NSTextField()
    private let corrToField = NSTextField()
    private let corrAddButton = NSButton(title: "", target: nil, action: nil)
    private let corrDeleteButton = NSButton(title: "", target: nil, action: nil)
    private let corrTable = NSTableView()

    // Hint words tab
    private let hintField = NSTextField()
    private let hintAddButton = NSButton(title: "", target: nil, action: nil)
    private let hintDeleteButton = NSButton(title: "", target: nil, action: nil)
    private let hintTable = NSTableView()

    private let corrFromColID = NSUserInterfaceItemIdentifier("corr.from")
    private let corrToColID = NSUserInterfaceItemIdentifier("corr.to")
    private let hintColID = NSUserInterfaceItemIdentifier("hint.word")

    init() {
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 540, height: 440),
            styleMask: [.titled, .closable, .miniaturizable, .resizable],
            backing: .buffered,
            defer: false
        )
        window.minSize = NSSize(width: 480, height: 380)
        window.center()
        window.isReleasedWhenClosed = false
        super.init(window: window)
        buildUI()
        refreshLocalizedStrings()
        reloadData()

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleWordsChanged),
            name: .malgeulCustomWordsChanged,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleLanguageChanged),
            name: .malgeulLanguageChanged,
            object: nil
        )
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    func showAndRefresh() {
        refreshLocalizedStrings()
        reloadData()
        showWindow(nil)
        window?.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        Task {
            await store.refresh(settings: settings)
        }
    }

    private func buildUI() {
        guard let content = window?.contentView else { return }

        subtitleLabel.font = .systemFont(ofSize: 11)
        subtitleLabel.textColor = .secondaryLabelColor
        subtitleLabel.lineBreakMode = .byWordWrapping
        subtitleLabel.maximumNumberOfLines = 2
        subtitleLabel.translatesAutoresizingMaskIntoConstraints = false

        refreshButton.target = self
        refreshButton.action = #selector(handleRefreshClicked)
        refreshButton.translatesAutoresizingMaskIntoConstraints = false

        let headerStack = NSStackView(views: [subtitleLabel, refreshButton])
        headerStack.orientation = .horizontal
        headerStack.alignment = .centerY
        headerStack.spacing = 10
        headerStack.translatesAutoresizingMaskIntoConstraints = false

        statusLabel.font = .systemFont(ofSize: 11)
        statusLabel.textColor = .secondaryLabelColor
        statusLabel.lineBreakMode = .byTruncatingTail
        statusLabel.translatesAutoresizingMaskIntoConstraints = false

        // Corrections tab
        let corrContainer = buildCorrectionsTab()
        let corrItem = NSTabViewItem(identifier: "corrections")
        corrItem.view = corrContainer
        tabView.addTabViewItem(corrItem)

        // Hint words tab
        let hintContainer = buildHintsTab()
        let hintItem = NSTabViewItem(identifier: "hints")
        hintItem.view = hintContainer
        tabView.addTabViewItem(hintItem)

        tabView.translatesAutoresizingMaskIntoConstraints = false

        content.addSubview(headerStack)
        content.addSubview(tabView)
        content.addSubview(statusLabel)

        NSLayoutConstraint.activate([
            headerStack.topAnchor.constraint(equalTo: content.topAnchor, constant: 14),
            headerStack.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 16),
            headerStack.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -16),

            tabView.topAnchor.constraint(equalTo: headerStack.bottomAnchor, constant: 10),
            tabView.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 16),
            tabView.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -16),
            tabView.bottomAnchor.constraint(equalTo: statusLabel.topAnchor, constant: -8),

            statusLabel.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 16),
            statusLabel.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -16),
            statusLabel.bottomAnchor.constraint(equalTo: content.bottomAnchor, constant: -12)
        ])
    }

    private func buildCorrectionsTab() -> NSView {
        let root = NSView()

        let fromCol = NSTableColumn(identifier: corrFromColID)
        fromCol.width = 210
        let toCol = NSTableColumn(identifier: corrToColID)
        toCol.width = 210
        corrTable.addTableColumn(fromCol)
        corrTable.addTableColumn(toCol)
        corrTable.dataSource = self
        corrTable.delegate = self
        corrTable.usesAlternatingRowBackgroundColors = true
        corrTable.allowsMultipleSelection = false

        let scroll = NSScrollView()
        scroll.documentView = corrTable
        scroll.hasVerticalScroller = true
        scroll.borderType = .bezelBorder
        scroll.translatesAutoresizingMaskIntoConstraints = false

        corrFromField.translatesAutoresizingMaskIntoConstraints = false
        corrToField.translatesAutoresizingMaskIntoConstraints = false
        corrAddButton.target = self
        corrAddButton.action = #selector(handleAddCorrection)
        corrDeleteButton.target = self
        corrDeleteButton.action = #selector(handleDeleteCorrection)

        let arrow = NSTextField(labelWithString: "→")
        arrow.font = .systemFont(ofSize: 13, weight: .medium)

        let inputRow = NSStackView(views: [corrFromField, arrow, corrToField, corrAddButton, corrDeleteButton])
        inputRow.orientation = .horizontal
        inputRow.spacing = 6
        inputRow.alignment = .centerY
        inputRow.translatesAutoresizingMaskIntoConstraints = false

        root.addSubview(scroll)
        root.addSubview(inputRow)

        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: root.topAnchor, constant: 8),
            scroll.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 6),
            scroll.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -6),
            scroll.bottomAnchor.constraint(equalTo: inputRow.topAnchor, constant: -10),

            inputRow.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 6),
            inputRow.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -6),
            inputRow.bottomAnchor.constraint(equalTo: root.bottomAnchor, constant: -8),

            corrFromField.widthAnchor.constraint(greaterThanOrEqualToConstant: 120),
            corrToField.widthAnchor.constraint(greaterThanOrEqualToConstant: 120)
        ])

        return root
    }

    private func buildHintsTab() -> NSView {
        let root = NSView()

        let wordCol = NSTableColumn(identifier: hintColID)
        wordCol.width = 440
        hintTable.addTableColumn(wordCol)
        hintTable.dataSource = self
        hintTable.delegate = self
        hintTable.usesAlternatingRowBackgroundColors = true
        hintTable.allowsMultipleSelection = false

        let scroll = NSScrollView()
        scroll.documentView = hintTable
        scroll.hasVerticalScroller = true
        scroll.borderType = .bezelBorder
        scroll.translatesAutoresizingMaskIntoConstraints = false

        hintField.translatesAutoresizingMaskIntoConstraints = false
        hintAddButton.target = self
        hintAddButton.action = #selector(handleAddHint)
        hintDeleteButton.target = self
        hintDeleteButton.action = #selector(handleDeleteHint)

        let inputRow = NSStackView(views: [hintField, hintAddButton, hintDeleteButton])
        inputRow.orientation = .horizontal
        inputRow.spacing = 6
        inputRow.alignment = .centerY
        inputRow.translatesAutoresizingMaskIntoConstraints = false

        root.addSubview(scroll)
        root.addSubview(inputRow)

        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: root.topAnchor, constant: 8),
            scroll.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 6),
            scroll.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -6),
            scroll.bottomAnchor.constraint(equalTo: inputRow.topAnchor, constant: -10),

            inputRow.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 6),
            inputRow.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -6),
            inputRow.bottomAnchor.constraint(equalTo: root.bottomAnchor, constant: -8),

            hintField.widthAnchor.constraint(greaterThanOrEqualToConstant: 200)
        ])

        return root
    }

    private func refreshLocalizedStrings() {
        window?.title = "\(settings.t("app.name")) · \(settings.t("words_title"))"
        subtitleLabel.stringValue = settings.t("words_subtitle")
        refreshButton.title = settings.t("words_refresh")

        tabView.tabViewItem(at: 0).label = settings.t("words_tab_corrections")
        tabView.tabViewItem(at: 1).label = settings.t("words_tab_hints")

        corrTable.tableColumn(withIdentifier: corrFromColID)?.title = settings.t("words_col_from")
        corrTable.tableColumn(withIdentifier: corrToColID)?.title = settings.t("words_col_to")
        corrFromField.placeholderString = settings.t("words_placeholder_from")
        corrToField.placeholderString = settings.t("words_placeholder_to")
        corrAddButton.title = settings.t("words_add")
        corrDeleteButton.title = settings.t("words_delete")

        hintTable.tableColumn(withIdentifier: hintColID)?.title = settings.t("words_col_hint")
        hintField.placeholderString = settings.t("words_placeholder_hint")
        hintAddButton.title = settings.t("words_add")
        hintDeleteButton.title = settings.t("words_delete")

        updateStatusLabel()
    }

    private func reloadData() {
        corrTable.reloadData()
        hintTable.reloadData()
        updateStatusLabel()
    }

    private func updateStatusLabel() {
        if store.isSyncing {
            statusLabel.textColor = .secondaryLabelColor
            statusLabel.stringValue = settings.t("words_syncing")
        } else if let err = store.lastErrorMessage {
            statusLabel.textColor = .systemRed
            statusLabel.stringValue = err
        } else if !store.payload.updatedAt.isEmpty {
            statusLabel.textColor = .secondaryLabelColor
            statusLabel.stringValue = settings.tf("words_synced_at", store.payload.updatedAt)
        } else {
            statusLabel.textColor = .secondaryLabelColor
            statusLabel.stringValue = settings.tf("words_count_summary", store.payload.corrections.count, store.payload.hintWords.count)
        }
    }

    @objc private func handleWordsChanged() {
        reloadData()
    }

    @objc private func handleLanguageChanged() {
        refreshLocalizedStrings()
    }

    @objc private func handleRefreshClicked() {
        Task {
            await store.refresh(settings: settings)
        }
    }

    @objc private func handleAddCorrection() {
        let fromVal = corrFromField.stringValue
        let toVal = corrToField.stringValue
        Task {
            let ok = await store.addCorrection(from: fromVal, to: toVal, settings: settings)
            if ok {
                await MainActor.run {
                    self.corrFromField.stringValue = ""
                    self.corrToField.stringValue = ""
                }
            }
        }
    }

    @objc private func handleDeleteCorrection() {
        let row = corrTable.selectedRow
        guard row >= 0 && row < store.payload.corrections.count else { return }
        let target = store.payload.corrections[row].from
        Task {
            _ = await store.deleteCorrection(from: target, settings: settings)
        }
    }

    @objc private func handleAddHint() {
        let word = hintField.stringValue
        Task {
            let ok = await store.addHintWord(word, settings: settings)
            if ok {
                await MainActor.run {
                    self.hintField.stringValue = ""
                }
            }
        }
    }

    @objc private func handleDeleteHint() {
        let row = hintTable.selectedRow
        guard row >= 0 && row < store.payload.hintWords.count else { return }
        let target = store.payload.hintWords[row]
        Task {
            _ = await store.deleteHintWord(target, settings: settings)
        }
    }

    // MARK: - NSTableViewDataSource / NSTableViewDelegate

    func numberOfRows(in tableView: NSTableView) -> Int {
        if tableView === corrTable {
            return store.payload.corrections.count
        }
        return store.payload.hintWords.count
    }

    func tableView(_ tableView: NSTableView, viewFor tableColumn: NSTableColumn?, row: Int) -> NSView? {
        guard let colID = tableColumn?.identifier else { return nil }
        let text: String
        if tableView === corrTable {
            guard row >= 0 && row < store.payload.corrections.count else { return nil }
            let pair = store.payload.corrections[row]
            text = (colID == corrFromColID) ? pair.from : pair.to
        } else {
            guard row >= 0 && row < store.payload.hintWords.count else { return nil }
            text = store.payload.hintWords[row]
        }

        let cellID = NSUserInterfaceItemIdentifier("cell.\(colID.rawValue)")
        let label: NSTextField
        if let reused = tableView.makeView(withIdentifier: cellID, owner: self) as? NSTextField {
            label = reused
        } else {
            label = NSTextField(labelWithString: "")
            label.identifier = cellID
            label.lineBreakMode = .byTruncatingTail
            label.font = .systemFont(ofSize: 12)
        }
        label.stringValue = text
        return label
    }
}
