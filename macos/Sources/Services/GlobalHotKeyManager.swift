import Foundation
import Carbon

/// Carbon global hotkey manager (`RegisterEventHotKey`).
/// Works without extra Input Monitoring permission.
/// Default shortcut: `Control + Shift + Space (⌃⇧Space)` (Toggle mode).
///
/// Uses `CFRunLoopPerformBlock(..., .commonModes)` + `CFRunLoopWakeUp` so hotkey callbacks
/// are never stalled by open menus or modal alerts.
final class GlobalHotKeyManager {
    static let shared = GlobalHotKeyManager()

    var onKeyDown: (() -> Void)?
    var onKeyUp: (() -> Void)?

    private var hotKeyRef: EventHotKeyRef?
    private var eventHandlerRef: EventHandlerRef?
    private var lastKeyDownTime: TimeInterval = 0
    private let hotKeyID = EventHotKeyID(signature: 0x4D474C31, id: 1) // "MGL1"

    private init() {}

    func register(config: HotKeyConfig) {
        unregister()
        installHandlerIfNeeded()

        var ref: EventHotKeyRef?
        let status = RegisterEventHotKey(
            config.keyCode,
            config.carbonModifiers,
            hotKeyID,
            GetEventDispatcherTarget(),
            0,
            &ref
        )
        if status == noErr {
            hotKeyRef = ref
            DiagnosticsLogStore.shared.record(category: "hotkey", event: "registered \(config.displayString)")
        } else {
            DiagnosticsLogStore.shared.record(category: "hotkey", event: "register_failed status=\(status)")
        }
    }

    func unregister() {
        if let ref = hotKeyRef {
            UnregisterEventHotKey(ref)
            hotKeyRef = nil
        }
    }

    private func installHandlerIfNeeded() {
        guard eventHandlerRef == nil else { return }
        var specs = [
            EventTypeSpec(eventClass: OSType(kEventClassKeyboard), eventKind: UInt32(kEventHotKeyPressed)),
            EventTypeSpec(eventClass: OSType(kEventClassKeyboard), eventKind: UInt32(kEventHotKeyReleased))
        ]
        let selfPtr = Unmanaged.passUnretained(self).toOpaque()
        let callback: EventHandlerUPP = { _, event, userData in
            guard let event, let userData else { return OSStatus(eventNotHandledErr) }
            let manager = Unmanaged<GlobalHotKeyManager>.fromOpaque(userData).takeUnretainedValue()

            var receivedID = EventHotKeyID()
            let paramStatus = GetEventParameter(
                event,
                EventParamName(kEventParamDirectObject),
                EventParamType(typeEventHotKeyID),
                nil,
                MemoryLayout<EventHotKeyID>.size,
                nil,
                &receivedID
            )
            if paramStatus == noErr {
                guard receivedID.signature == manager.hotKeyID.signature,
                      receivedID.id == manager.hotKeyID.id else {
                    return OSStatus(eventNotHandledErr)
                }
            }

            let kind = GetEventKind(event)
            let mainRunLoop = CFRunLoopGetMain()
            CFRunLoopPerformBlock(mainRunLoop, CFRunLoopMode.commonModes.rawValue) {
                if kind == UInt32(kEventHotKeyPressed) {
                    let now = ProcessInfo.processInfo.systemUptime
                    guard now - manager.lastKeyDownTime > 0.18 else { return }
                    manager.lastKeyDownTime = now
                    DiagnosticsLogStore.shared.record(category: "hotkey", event: "key_down")
                    manager.onKeyDown?()
                } else if kind == UInt32(kEventHotKeyReleased) {
                    DiagnosticsLogStore.shared.record(category: "hotkey", event: "key_up")
                    manager.onKeyUp?()
                }
            }
            CFRunLoopWakeUp(mainRunLoop)
            return noErr
        }
        let status = InstallEventHandler(
            GetEventDispatcherTarget(),
            callback,
            specs.count,
            &specs,
            selfPtr,
            &eventHandlerRef
        )
        if status != noErr {
            DiagnosticsLogStore.shared.record(category: "hotkey", event: "install_handler_failed status=\(status)")
        }
    }

    deinit {
        unregister()
        if let handler = eventHandlerRef {
            RemoveEventHandler(handler)
        }
    }
}
