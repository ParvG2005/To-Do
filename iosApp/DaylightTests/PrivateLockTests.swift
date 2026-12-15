import Testing
import UIKit
@testable import Daylight

@MainActor
struct PrivateLockTests {
    @Test func noPasscodeDisablesPrivate() async {
        let lock = PrivateLock(canAuthenticate: { false }, authenticate: { _ in
            Issue.record("Should not start authentication without a passcode")
            return true
        })
        #expect(!lock.canUsePrivate)
        let accepted = await lock.unlock()
        #expect(!accepted)
        #expect(!lock.isUnlocked)
        #expect(lock.message != nil)
    }

    @Test func authenticationFailureStaysLocked() async {
        let lock = PrivateLock(canAuthenticate: { true }, authenticate: { _ in false })
        let accepted = await lock.unlock()
        #expect(!accepted)
        #expect(!lock.isUnlocked)
        #expect(!lock.isAuthenticating)
    }

    @Test(arguments: [0, 60, 300])
    func foregroundDelay(seconds: Int) async {
        var instant = ContinuousClock.now
        let lock = PrivateLock(now: { instant }, canAuthenticate: { true }, authenticate: { _ in true })
        await lock.unlock()
        #expect(lock.isUnlocked)
        lock.sceneChanged(.inactive, delaySeconds: seconds)
        #expect(lock.isUnlocked)
        lock.sceneChanged(.background, delaySeconds: seconds)
        #expect(lock.isUnlocked == (seconds > 0))
        if seconds > 0 {
            instant += .seconds(seconds - 1)
            lock.sceneChanged(.active, delaySeconds: seconds)
            #expect(lock.isUnlocked)
            lock.sceneChanged(.background, delaySeconds: seconds)
            instant += .seconds(seconds)
            lock.sceneChanged(.active, delaySeconds: seconds)
            #expect(!lock.isUnlocked)
        }
    }

    @Test func deviceLockResetsSessionEvenDuringGracePeriod() async {
        let notifications = NotificationCenter()
        var calls = 0
        let lock = PrivateLock(notifications: notifications, canAuthenticate: { true }, authenticate: { _ in
            calls += 1
            return true
        })
        await lock.unlock()
        await lock.unlock()
        #expect(calls == 1)
        lock.sceneChanged(.background, delaySeconds: 300)
        notifications.post(name: UIApplication.protectedDataWillBecomeUnavailableNotification, object: nil)
        #expect(!lock.isUnlocked)
        lock.sceneChanged(.active, delaySeconds: 300)
        #expect(!lock.isUnlocked)
        await lock.unlock()
        #expect(calls == 2)
    }

    @Test func invalidatedAuthenticationCannotUnlock() async {
        let notifications = NotificationCenter()
        var session: PrivateLock?
        let lock = PrivateLock(notifications: notifications, canAuthenticate: { true }, authenticate: { _ in
            session?.lock()
            return true
        })
        session = lock
        let accepted = await lock.unlock()
        #expect(!accepted)
        #expect(!lock.isUnlocked)
        session = nil
    }
}
