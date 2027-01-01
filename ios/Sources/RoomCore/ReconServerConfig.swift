import Foundation

/// Address and access token of the computer that runs services/room-recon.
public struct ReconServerConfig: Equatable, Sendable, CustomStringConvertible {
    public let baseUrl: String
    public let token: String?

    /// Accepts what a person types, like "192.168.1.20". Throws a `ReconAddressError` they can read.
    public init(address: String, token: String) throws {
        baseUrl = try Self.normalize(address)
        let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
        self.token = trimmed.isEmpty ? nil : trimmed
    }

    /// Keeps the token out of logs.
    public var description: String {
        "ReconServerConfig(baseUrl=\(baseUrl), token=\(token == nil ? "none" : "set"))"
    }

    private static let defaultPort = 8000

    /// Unencrypted http is accepted only for addresses on a private network, because room photos and
    /// the token would otherwise cross the internet in the clear.
    private static func normalize(_ input: String) throws -> String {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        while text.hasSuffix("/") { text.removeLast() }
        guard !text.isEmpty else { throw ReconAddressError("Enter the server address.") }

        let invalid = ReconAddressError("That does not look like a server address. Example: 192.168.1.20:8000")
        let address = text.contains("://") ? text : "http://\(text)"
        guard var url = URLComponents(string: address, encodingInvalidCharacters: false) else { throw invalid }
        let scheme = url.scheme?.lowercased()
        guard scheme == "http" || scheme == "https" else {
            throw ReconAddressError("The address must start with http:// or https://.")
        }
        guard let host = url.host?.lowercased(), !host.isEmpty, url.user == nil, url.password == nil,
              url.query == nil, url.fragment == nil, url.path.isEmpty,
              url.port.map({ (1...65535).contains($0) }) ?? true
        else { throw invalid }
        guard scheme == "https" || isPrivate(host) else {
            throw ReconAddressError("Use an https:// address for servers outside your own network.")
        }

        url.scheme = scheme
        url.host = host
        if url.port == nil, scheme == "http" { url.port = defaultPort }
        guard let normalized = url.string else { throw invalid }
        return normalized
    }

    private static func isPrivate(_ host: String) -> Bool {
        if host == "localhost" || host.hasSuffix(".local") { return true }
        let parts = host.split(separator: ".", omittingEmptySubsequences: false)
        // Networking code can read "010" as octal, so only plain decimal numbers count.
        let octets = parts.compactMap { part in Int(part).flatMap { String($0) == part ? $0 : nil } }
        guard parts.count == 4, octets.count == 4, octets.allSatisfy({ (0...255).contains($0) }) else { return false }
        switch (octets[0], octets[1]) {
        case (10, _), (127, _), (172, 16...31), (192, 168), (169, 254): return true
        case (100, 64...127): return true // carrier-grade NAT range, used by Tailscale
        default: return false
        }
    }
}

public struct ReconAddressError: LocalizedError, Equatable {
    private let message: String
    public var errorDescription: String? { message }

    init(_ message: String) {
        self.message = message
    }
}
