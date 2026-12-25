import SwiftUI

public extension View {
    func onChangeCompat(of value: some Equatable, _ action: @escaping () -> Void) -> some View {
//        if #available(iOS 17.0, macOS 14.0, tvOS 17.0, watchOS 10.0, *) {
//            return onChange(of: value, action)
//        } else {
        onChange(of: value) { _ in
            action()
        }
//        }
    }

    func onChangeCompat<V>(of value: V, _ action: @escaping (_ newValue: V) -> Void) -> some View where V: Equatable {
//        if #available(iOS 17.0, macOS 14.0, tvOS 17.0, watchOS 10.0, *) {
//            return onChange(of: value) { _, newValue in
//                action(newValue)
//            }
//        } else {
        onChange(of: value, perform: action)
//        }
    }

    @ViewBuilder
    func autocorrectionDisabledCompat(_ disable: Bool = true) -> some View {
        if #available(iOS 16.0, macOS 13.0, tvOS 16.0, watchOS 9.0, *) {
            autocorrectionDisabled(disable)
        } else {
            disableAutocorrection(disable)
        }
    }

    @ViewBuilder
    func hideTabBarCompat() -> some View {
        #if os(iOS)
            if #available(iOS 16.0, *) {
                toolbar(.hidden, for: .tabBar)
            } else {
                self
            }
        #else
            self
        #endif
    }
}
