import CoreHaptics
import GameController

/// Vibration for game controllers that have it (DualShock 4, DualSense, Xbox, some MFi) and for the iPhone itself with
/// the touch controls: one steady rumble per device, as strong as the game drives the DualShock's motors.
final class ControllerRumble {
    private final class Motor {
        let engine: CHHapticEngine
        let player: CHHapticAdvancedPatternPlayer
        var level: Float = 0

        init?(_ engine: CHHapticEngine?) {
            guard let engine else { return nil }
            do {
                try engine.start()
                let rumble = CHHapticEvent(eventType: .hapticContinuous, parameters: [
                    CHHapticEventParameter(parameterID: .hapticIntensity, value: 1),
                    CHHapticEventParameter(parameterID: .hapticSharpness, value: 0.4)
                ], relativeTime: 0, duration: 10)
                let player = try engine.makeAdvancedPlayer(with: CHHapticPattern(events: [rumble], parameters: []))
                player.loopEnabled = true
                self.engine = engine
                self.player = player
            } catch {
                AppLog.write("controller vibration is not available: \(error.localizedDescription)")
                return nil
            }
        }

        func set(_ wanted: Float) throws {
            guard wanted != level else { return }
            if wanted == 0 { try player.stop(atTime: CHHapticTimeImmediate) }
            else {
                if level == 0 { try player.start(atTime: CHHapticTimeImmediate) }
                try player.sendParameters([CHHapticDynamicParameter(parameterID: .hapticIntensityControl, value: wanted, relativeTime: 0)],
                                          atTime: CHHapticTimeImmediate)
            }
            level = wanted
        }
    }

    private var motors: [ObjectIdentifier: Motor] = [:]
    /// Controllers whose vibration could not start: not asked again until they reconnect.
    private var silent: Set<ObjectIdentifier> = []

    func set(_ controller: GCController, _ level: Float) {
        let id = ObjectIdentifier(controller)
        if motors[id] == nil {
            guard level > 0, !silent.contains(id) else { return }
            guard let motor = Motor(controller.haptics?.createEngine(withLocality: .default)) else { silent.insert(id); return }
            motors[id] = motor
        }
        // The system can stop the haptic engine (the app went to the background): start a new one next time.
        do { try motors[id]?.set(level) } catch { motors[id] = nil }
    }

    private var phone: Motor?
    private var phoneSilent = !CHHapticEngine.capabilitiesForHardware().supportsHaptics   // iPads and the Apple TV

    func setPhone(_ level: Float) {
        if phone == nil {
            guard level > 0, !phoneSilent else { return }
            let engine = try? CHHapticEngine()
            engine?.playsHapticsOnly = true
            phone = Motor(engine)
            if phone == nil { phoneSilent = true; return }
        }
        do { try phone?.set(level) } catch { phone = nil }
    }

    func stopAll() {
        if let phone { try? phone.set(0); phone.engine.stop() }
        phone = nil
        for motor in motors.values { try? motor.set(0); motor.engine.stop() }
        motors = [:]
    }

    /// Controllers came or went.
    func forget() { stopAll(); silent = [] }
}
