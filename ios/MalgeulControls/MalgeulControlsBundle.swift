#if canImport(WidgetKit) && canImport(SwiftUI)
import WidgetKit
import SwiftUI

@main
@available(iOS 18.0, *)
struct MalgeulControlsBundle: WidgetBundle {
    var body: some Widget {
        MalgeulDictationControl()
    }
}
#endif
