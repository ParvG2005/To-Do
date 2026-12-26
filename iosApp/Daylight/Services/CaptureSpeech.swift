import AVFAudio
import Observation
import Speech
import UIKit

/// Keeps AVAudioEngine’s realtime tap off the main actor. Speech owns buffer synchronization.
private final class SpeechInput: @unchecked Sendable {
    let request = SFSpeechAudioBufferRecognitionRequest()

    func install(on node: AVAudioInputNode, format: AVAudioFormat) {
        node.installTap(onBus: 0, bufferSize: 1024, format: format) { [self] buffer, _ in
            request.append(buffer)
        }
    }
}

@MainActor @Observable
final class CaptureSpeech {
    private let recognizer: SFSpeechRecognizer?
    private(set) var isListening = false
    private(set) var message: String?
    /// The message is about a permission that only Settings can turn back on.
    private(set) var denied = false
    var isAvailable: Bool { recognizer?.supportsOnDeviceRecognition == true }

    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var recognition: SFSpeechRecognitionTask?
    @ObservationIgnored private var engine: AVAudioEngine?
    @ObservationIgnored private var input: SpeechInput?
    @ObservationIgnored private var sessionActive = false
    @ObservationIgnored private var observers: [NSObjectProtocol] = []

    init() {
        let local = SFSpeechRecognizer(locale: .autoupdatingCurrent)
        recognizer = local?.supportsOnDeviceRecognition == true ? local :
            SFSpeechRecognizer(locale: Locale(identifier: "en-US"))
        for name in [UIApplication.didEnterBackgroundNotification,
                     AVAudioSession.interruptionNotification] {
            observers.append(NotificationCenter.default.addObserver(
                forName: name, object: nil, queue: .main
            ) { [weak self] _ in MainActor.assumeIsolated { self?.stop() } })
        }
    }

    isolated deinit {
        for observer in observers { NotificationCenter.default.removeObserver(observer) }
        stop()
    }

    func start(onText: @escaping @MainActor (String) -> Void) async {
        guard !isListening else { return }
        message = nil
        denied = false
        guard isAvailable, let recognizer else {
            message = String(localized: "On-device dictation isn’t available. Type the task instead.")
            return
        }
        isListening = true
        generation += 1
        let token = generation
        let allowed = await withCheckedContinuation { continuation in
            SFSpeechRecognizer.requestAuthorization { @Sendable status in
                continuation.resume(returning: status == .authorized)
            }
        }
        guard generation == token else { return }
        guard allowed, await AVAudioApplication.requestRecordPermission() else {
            guard generation == token else { return }
            message = String(localized: "Allow Speech Recognition and Microphone in Settings to dictate tasks.")
            denied = true
            stop()
            return
        }
        guard generation == token else { return }
        guard !Task.isCancelled else { stop(); return }

        do {
            let audio = AVAudioSession.sharedInstance()
            try audio.setCategory(.record, mode: .measurement)
            try audio.setActive(true)
            sessionActive = true
            let engine = AVAudioEngine()
            let node = engine.inputNode
            let format = node.outputFormat(forBus: 0)
            guard format.channelCount > 0, format.sampleRate > 0 else {
                message = String(localized: "No microphone is available.")
                stop()
                return
            }
            let input = SpeechInput()
            input.request.requiresOnDeviceRecognition = true
            input.request.shouldReportPartialResults = true
            input.install(on: node, format: format)
            self.input = input
            self.engine = engine
            recognition = recognizer.recognitionTask(with: input.request) { @Sendable [weak self] result, error in
                let text = result?.bestTranscription.formattedString
                let failed = error != nil
                let finished = result?.isFinal == true
                Task { @MainActor in
                    guard let self, self.generation == token else { return }
                    if let text, !text.isEmpty { onText(text) }
                    if failed {
                        self.message = String(localized: "Dictation stopped. Try again or type your task.")
                    }
                    if finished || failed { self.stop() }
                }
            }
            engine.prepare()
            try engine.start()
        } catch {
            message = String(localized: "Couldn’t start the microphone. Try again or type your task.")
            stop()
        }
    }

    func stop() {
        guard isListening else { return }
        generation += 1
        isListening = false
        engine?.stop()
        engine?.inputNode.removeTap(onBus: 0)
        engine = nil
        input?.request.endAudio()
        input = nil
        recognition?.cancel()
        recognition = nil
        if sessionActive {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            sessionActive = false
        }
    }
}
