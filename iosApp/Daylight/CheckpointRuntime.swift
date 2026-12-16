#if CHECKPOINT_PREVIEW && DEBUG && targetEnvironment(simulator)
import Foundation
import CryptoKit
import CheckpointLlama

// The isolated preview build links a CPU-only llama.cpp. No weights in the app bundle.
final class CheckpointRuntime: @unchecked Sendable {
    static let shared = CheckpointRuntime()
    private let lock = NSLock()
    private var model: OpaquePointer?
    private struct Failure: LocalizedError {
        let errorDescription: String?
        init(_ text: String) { errorDescription = text }
    }

    private func load() throws -> OpaquePointer {
        if let model { return model }
        llama_backend_init()
        var settings = llama_model_default_params()
        settings.n_gpu_layers = 0
        let file = URL.documentsDirectory.appending(path: "model.gguf")
        guard let pointer = llama_model_load_from_file(file.path, settings) else {
            throw Failure("Could not open the local model.")
        }
        model = pointer
        return pointer
    }

    private func render(_ messages: String) throws -> String {
        struct Turn: Decodable { let role, content: String }
        let turns = try JSONDecoder().decode([Turn].self, from: Data(messages.utf8))
        guard turns.map(\.role) == ["system", "user"] else { throw Failure("Invalid prompt.") }
        return turns.map { "<|im_start|>\($0.role)\n\($0.content)<|im_end|>\n" }.joined()
            + "<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    private func tokens(_ text: String, _ model: OpaquePointer) throws -> [Int32] {
        var ids = Array(repeating: Int32(0), count: text.utf8.count + 8)
        let capacity = Int32(ids.count)
        let n = llama_tokenize(llama_model_get_vocab(model), text, Int32(text.utf8.count), &ids, capacity, false, true)
        guard n > 0 else { throw Failure("Could not tokenize this request.") }
        return Array(ids.prefix(Int(n)))
    }

    private func reportFirst(tokens: Int, started: TimeInterval) {
        let ms = Int(1000 * (ProcessInfo.processInfo.systemUptime - started))
        var info = mach_task_basic_info()
        var count = mach_msg_type_number_t(MemoryLayout.size(ofValue: info) / MemoryLayout<integer_t>.size)
        let status = withUnsafeMutablePointer(to: &info) { pointer in
            pointer.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(MACH_TASK_BASIC_INFO), $0, &count)
            }
        }
        let rss = status == KERN_SUCCESS ? Int(info.resident_size / 1048576) : -1
        FileHandle.standardOutput.write(Data("[Checkpoint] tokens=\(tokens) firstMs=\(ms) rssMiB=\(rss)\n".utf8))
    }

    // Once a key is present, missing credentials or transport errors must never
    // silently route a request to the simulator's native model.
    private let keyURL = URL.documentsDirectory.appending(path: "preview-api.key")
    private var selectedAPI = false
    private var lastCount: (digest: SHA256.Digest, tokens: Int)?
    private var useAPI: Bool {
        lock.withLock {
            if !selectedAPI { selectedAPI = FileManager.default.fileExists(atPath: keyURL.path) }
            return selectedAPI
        }
    }

    private final class NoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        func urlSession(_ session: URLSession, task: URLSessionTask,
                        willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest,
                        completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private func session(timeout: TimeInterval) -> URLSession {
        let config = URLSessionConfiguration.ephemeral
        config.connectionProxyDictionary = ["HTTPEnable": false, "HTTPSEnable": false, "SOCKSEnable": false,
                                            "ProxyAutoConfigEnable": false, "ProxyAutoDiscoveryEnable": false]
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.timeoutIntervalForRequest = timeout
        config.timeoutIntervalForResource = timeout
        return URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }

    private func post(_ endpoint: String, prompt: String) throws -> URLRequest {
        guard let key = try? String(contentsOf: keyURL, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
              !key.isEmpty, key.utf8.allSatisfy({ (33...126).contains($0) }) else {
            throw Failure("The local preview key is unavailable.")
        }
        var request = URLRequest(url: URL(string: "http://127.0.0.1:18793/\(endpoint)")!)
        request.httpMethod = "POST"
        let digest = Data(SHA256.hash(data: Data(prompt.utf8))).base64EncodedString()
        request.setValue(digest, forHTTPHeaderField: "X-Daylight-Prompt-SHA256")
        request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        request.httpBody = try JSONEncoder().encode(["prompt": prompt])
        return request
    }

    private final class CountReply: @unchecked Sendable {
        let ready = DispatchSemaphore(value: 0)
        // One writer, read only after the semaphore signals.
        var tokens = 0
    }

    // The shared Kotlin store's count callback is synchronous on a worker thread.
    private func remoteCount(_ prompt: String) throws -> Int {
        guard !Thread.isMainThread else { throw Failure("Token counting needs a worker thread.") }
        try _Concurrency.Task.checkCancellation()
        let request = try post("count", prompt: prompt)
        let client = session(timeout: 15)
        defer { client.invalidateAndCancel() }
        let reply = CountReply()
        let task = client.dataTask(with: request) { data, response, error in
            defer { reply.ready.signal() }
            guard error == nil, (response as? HTTPURLResponse)?.statusCode == 200,
                  let data, data.count <= 4096,
                  let result = try? JSONDecoder().decode([String: Int].self, from: data),
                  result.count == 1, let count = result["count"], (1...Int(Int32.max)).contains(count) else { return }
            reply.tokens = count
        }
        task.resume()
        let deadline = ContinuousClock.now.advanced(by: .seconds(16))
        while reply.ready.wait(timeout: .now() + .milliseconds(50)) == .timedOut {
            try _Concurrency.Task.checkCancellation()
            guard ContinuousClock.now < deadline else { throw Failure("Local token counting timed out.") }
        }
        try _Concurrency.Task.checkCancellation()
        guard reply.tokens > 0 else { throw Failure("Local token counting failed.") }
        return reply.tokens
    }

    func count(messages: String) throws -> Int {
        let text = try render(messages)
        guard useAPI else { return try lock.withLock { try tokens(text, load()).count } }
        let count = try remoteCount(text)
        lock.withLock { lastCount = (SHA256.hash(data: Data(text.utf8)), count) }
        return count
    }

    func generate(messages: String) async throws -> String {
        let text = try render(messages)
        guard useAPI else { return try lock.withLock { try decode(text) } }
        let digest = SHA256.hash(data: Data(text.utf8))
        let cached = lock.withLock { lastCount }
        let count: Int
        if let cached, cached.digest == digest { count = cached.tokens }
        else { count = try remoteCount(text) }
        guard count <= 832 else { throw Failure("The request is too long.") }
        let request = try post("generate", prompt: text)
        let client = session(timeout: 110)
        defer { client.invalidateAndCancel() }
        let started = ProcessInfo.processInfo.systemUptime
        return try await withTaskCancellationHandler {
            try _Concurrency.Task.checkCancellation()
            let (bytes, response) = try await client.bytes(for: request)
            guard (response as? HTTPURLResponse)?.statusCode == 200 else {
                throw Failure("The local preview server rejected the request.")
            }
            var line = Data()
            var output = ""
            var done = false
            let decoder = JSONDecoder()
            let invalid = Failure("Incomplete or malformed local preview response.")
            for try await byte in bytes {
                try _Concurrency.Task.checkCancellation()
                guard !done, line.count <= 65536 else { throw invalid }
                if byte != 10 { line.append(byte); continue }
                defer { line.removeAll(keepingCapacity: true) }
                if let event = try? decoder.decode([String: String].self, from: line), event.count == 1 {
                    if let delta = event["delta"] {
                        guard !delta.isEmpty, output.utf8.count + delta.utf8.count <= 32768 else { throw invalid }
                        if output.isEmpty { reportFirst(tokens: count, started: started) }
                        output += delta
                    } else if event["error"] == "limit" {
                        throw Failure("Response exceeded the local preview limit.")
                    } else if event["error"] == "failed" {
                        throw Failure("Local preview generation failed.")
                    } else { throw invalid }
                } else if let event = try? decoder.decode([String: Bool].self, from: line), event == ["done": true] {
                    done = true
                } else { throw invalid }
            }
            try _Concurrency.Task.checkCancellation()
            guard done, line.isEmpty, !output.isEmpty else { throw invalid }
            let elapsed = Int(1000 * (ProcessInfo.processInfo.systemUptime - started))
            FileHandle.standardOutput.write(Data("[Checkpoint] totalMs=\(elapsed)\n".utf8))
            return output
        } onCancel: {
            client.invalidateAndCancel()
        }
    }

    private func decode(_ text: String) throws -> String {
        let started = ProcessInfo.processInfo.systemUptime
        let m = try load()
        var ids = try tokens(text, m)
        guard ids.count <= 832 else { throw Failure("The request is too long.") }
        var parameters = llama_context_default_params()
        parameters.n_ctx = 1024
        parameters.n_batch = 1024
        parameters.n_threads = 3
        parameters.n_threads_batch = 3
        guard let context = llama_init_from_model(m, parameters) else { throw Failure("Context initialization failed.") }
        defer { llama_free(context) }
        guard let sampler = llama_sampler_init_greedy() else { throw Failure("Sampler initialization failed.") }
        defer { llama_sampler_free(sampler) }
        var bytes = Data()
        let vocab = llama_model_get_vocab(m)
        // Reserve at least 192 tokens when admitting a prompt, then use the available window.
        let available = 1024 - ids.count
        for step in 0..<available {
            try _Concurrency.Task.checkCancellation()
            let result = ids.withUnsafeMutableBufferPointer { buffer in
                llama_decode(context, llama_batch_get_one(buffer.baseAddress, Int32(buffer.count)))
            }
            guard result == 0 else { throw Failure("Local decoding failed.") }
            let token = llama_sampler_sample(sampler, context, -1)
            if step == 0 {
                reportFirst(tokens: ids.count, started: started)
            }
            if token == 151645 { return String(decoding: bytes, as: UTF8.self) }
            guard !llama_vocab_is_eog(vocab, token) else { throw Failure("Unexpected stop token.") }
            var buffer = [CChar](repeating: 0, count: 512)
            let n = llama_token_to_piece(vocab, token, &buffer, 512, 0, false)
            guard n >= 0 else { throw Failure("Invalid response token.") }
            bytes.append(contentsOf: buffer.prefix(Int(n)).map { UInt8(bitPattern: $0) })
            ids = [token]
        }
        throw Failure("Response exceeded the local preview limit.")
    }
}
#endif
