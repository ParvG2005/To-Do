import LocalAuthentication
import Observation
import SwiftUI

/// One authentication opens all private content for the current foreground session.
@MainActor @Observable
final class PrivateLock {
    private(set) var isUnlocked = false
    private(set) var isAuthenticating = false
    private(set) var message: String?
    private(set) var canUsePrivate: Bool

    @ObservationIgnored private let authenticate: @MainActor (LAContext) async throws -> Bool
    @ObservationIgnored private let canAuthenticate: () -> Bool
    @ObservationIgnored private let now: () -> ContinuousClock.Instant
    @ObservationIgnored private var context: LAContext?
    @ObservationIgnored private var deadline: ContinuousClock.Instant?
    @ObservationIgnored private var expiry: Task<Void, Never>?
    @ObservationIgnored private var backgrounded = false
    private let notifications: NotificationCenter
    @ObservationIgnored private var protectionObserver: NSObjectProtocol?

    init(
        notifications: NotificationCenter = .default,
        now: @escaping () -> ContinuousClock.Instant = { .now },
        canAuthenticate: @escaping () -> Bool = {
            LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
        },
        authenticate: @escaping @MainActor (LAContext) async throws -> Bool = { context in
            try await context.evaluatePolicy(
                .deviceOwnerAuthentication,
                localizedReason: String(localized: "Unlock your private lists in Daylight.")
            )
        }
    ) {
        self.notifications = notifications
        self.now = now
        self.canAuthenticate = canAuthenticate
        self.authenticate = authenticate
        canUsePrivate = canAuthenticate()
        protectionObserver = notifications.addObserver(
            forName: UIApplication.protectedDataWillBecomeUnavailableNotification,
            object: nil, queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated { self?.lock() }
        }
    }

    isolated deinit {
        expiry?.cancel()
        if let protectionObserver {
            notifications.removeObserver(protectionObserver)
        }
    }

    @discardableResult
    func unlock() async -> Bool {
        guard !backgrounded, !isAuthenticating else { return false }
        canUsePrivate = canAuthenticate()
        guard canUsePrivate else {
            lock()
            message = String(localized: "Set a device passcode to use Private.")
            return false
        }
        if isUnlocked { return true }
        let attempt = LAContext()
        context = attempt
        message = nil
        isAuthenticating = true
        defer {
            if context === attempt {
                context = nil
                isAuthenticating = false
            }
        }
        do {
            let accepted = try await authenticate(attempt)
            guard context === attempt, !backgrounded, !Task.isCancelled else { return false }
            isUnlocked = accepted
            return accepted
        } catch {
            guard context === attempt else { return false }
            if let code = (error as? LAError)?.code,
               [.userCancel, .systemCancel, .appCancel].contains(code) { return false }
            message = String(localized: "Couldn’t unlock. Try again using your device passcode.")
            return false
        }
    }

    func lock() {
        context?.invalidate()
        context = nil
        isAuthenticating = false
        isUnlocked = false
        expiry?.cancel()
        expiry = nil
        deadline = nil
        message = nil
    }

    func sceneChanged(_ phase: ScenePhase, delaySeconds: Int) {
        switch phase {
        case .active:
            backgrounded = false
            canUsePrivate = canAuthenticate()
            // iOS may have suspended the task while the deadline passed.
            if !canUsePrivate || deadline.map({ now() >= $0 }) == true { lock() }
            expiry?.cancel()
            expiry = nil
            deadline = nil
        case .background:
            guard !backgrounded else { return }
            backgrounded = true
            guard isUnlocked, delaySeconds > 0 else { lock(); return }
            let limit = now().advanced(by: .seconds(delaySeconds))
            deadline = limit
            expiry = Task { [weak self] in
                do { try await Task.sleep(for: .seconds(delaySeconds)) } catch { return }
                guard self?.deadline == limit else { return }
                self?.lock()
            }
        default:
            // Face ID and permission prompts can transiently make the app inactive.
            break
        }
    }
}
