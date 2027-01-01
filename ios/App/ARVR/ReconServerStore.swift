import Foundation
import RoomCore
import Security

/// Remembers the scan server. The address is an ordinary setting, the access token is in the Keychain.
enum ReconServerStore {
    private static let addressKey = "reconServerAddress"
    private static let tokenItem: [CFString: Any] = [
        kSecClass: kSecClassGenericPassword,
        kSecAttrService: "com.arvr.app.recon-server",
        kSecAttrAccount: "access-token",
    ]

    static func load() -> ReconServerConfig? {
        guard let address = UserDefaults.standard.string(forKey: addressKey) else { return nil }
        return try? ReconServerConfig(address: address, token: loadToken())
    }

    static func save(_ config: ReconServerConfig) throws {
        let deleted = SecItemDelete(tokenItem as CFDictionary)
        guard deleted == errSecSuccess || deleted == errSecItemNotFound else { throw KeychainError() }
        if let token = config.token {
            var item = tokenItem
            item[kSecValueData] = Data(token.utf8)
            item[kSecAttrAccessible] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            guard SecItemAdd(item as CFDictionary, nil) == errSecSuccess else { throw KeychainError() }
        }
        UserDefaults.standard.set(config.baseUrl, forKey: addressKey)
    }

    private static func loadToken() -> String {
        var query = tokenItem
        query[kSecReturnData] = true
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data
        else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    private struct KeychainError: Error {}
}
