import Foundation
import Libbox
import SwiftUI

public struct OutboundGroup: Codable, Identifiable, Equatable {
    public var id: String { tag }
    let tag: String
    let type: String
    let icon: String
    var selected: String
    let selectable: Bool
    var isExpand: Bool
    let items: [OutboundGroupItem]
    var isSubnetGroup: Bool = false

    var hashValue: Int {
        var value = tag.hashValue
        (value, _) = value.addingReportingOverflow(selected.hashValue)
        (value, _) = value.addingReportingOverflow(isSubnetGroup.hashValue)
        for item in items {
            (value, _) = value.addingReportingOverflow(item.urlTestTime.hashValue)
        }
        return value
    }
}

public extension OutboundGroup {
    var displayType: String {
        LibboxProxyDisplayType(type)
    }
}
