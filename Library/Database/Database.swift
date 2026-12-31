import Foundation
import GRDB

actor Database {
    private static var writer: (any DatabaseWriter)?

    static func sharedWriter() throws -> any DatabaseWriter {
        if let writer {
            return writer
        }
        try FileManager.default.createDirectory(at: FilePath.sharedDirectory, withIntermediateDirectories: true)
        var configuration = Configuration()
        configuration.busyMode = .timeout(5.0)
        let database = try DatabasePool(
            path: FilePath.sharedDirectory.appendingPathComponent("settings.db").relativePath,
            configuration: configuration
        )
        var migrator = DatabaseMigrator().disablingDeferredForeignKeyChecks()
        migrator.registerMigration("initialize") { db in
            try db.create(table: "profiles") { t in
                t.autoIncrementedPrimaryKey("id")
                t.column("name", .text).notNull()
                t.column("order", .integer).notNull()
                t.column("type", .integer).notNull().defaults(to: ProfileType.local.rawValue)
                t.column("path", .text).notNull()
                t.column("remoteURL", .text)
                t.column("autoUpdate", .boolean).notNull().defaults(to: false)
                t.column("lastUpdated", .datetime)
            }
            try db.create(table: "preferences") { t in
                t.primaryKey("name", .text, onConflict: .replace).notNull()
                t.column("data", .blob)
            }
        }
        migrator.registerMigration("add_auto_update_interval") { db in
            try db.alter(table: "profiles") { t in
                t.add(column: "autoUpdateInterval", .integer).notNull().defaults(to: 0)
            }
        }

        try migrator.migrate(database)
        writer = database
        return database
    }
}
