import SwiftUI
@preconcurrency import HealthKit

@MainActor final class TrackHealth {
    private let store = HKHealthStore()
    private var running = Set<String>()
    static var available:Bool { HKHealthStore.isHealthDataAvailable() }
    private func type(_ key:String) -> HKSampleType? {
        switch key {
        case "fitness": HKObjectType.workoutType()
        case "water": HKObjectType.quantityType(forIdentifier:.dietaryWater)
        case "sleep": HKObjectType.categoryType(forIdentifier:.sleepAnalysis)
        case "period": HKObjectType.categoryType(forIdentifier:.menstrualFlow)
        default: nil
        }
    }
    static let denied = "Daylight isn’t allowed to use Apple Health. In the Health app, tap your profile picture, then Apps, then Daylight, and turn on access. Or turn this off here and save."
    /// Asks for the access `t` needs. Fails only for writing that was just turned on, so a tracker already set to write can still be edited.
    func authorize(_ t:Tracker,was old:Tracker) async throws {
        guard let kind = t.starterKind,let object = type(kind),Self.available else { return }
        let reads:Set<HKObjectType> = t.healthRead ? [object] : []
        if t.healthWrite || t.healthRead { try await store.requestAuthorization(toShare:t.healthWrite ? [object] : [],read:reads) }
        if t.healthWrite && !old.healthWrite && store.authorizationStatus(for:object) != .sharingAuthorized { throw CocoaError(.fileWriteNoPermission) }
    }
    func refresh(_ model:Planner) async {
        guard Self.available else { return }
        struct Source: Decodable { let id, kind: String; let through: Int64? }
        guard let inputs = try? JSONDecoder().decode([Source].self,from:Data(model.store.healthImports().utf8)) else { return }
        for tracker in inputs {
            if Task.isCancelled { return }
            await refreshOne(tracker.id,kind:tracker.kind,model:model,through:tracker.through)
        }
    }
    private func samples(_ object:HKSampleType,from:Date,to:Date) async throws -> [HKSample] {
        let filter = HKQuery.predicateForSamples(withStart:from,end:to,options:.strictStartDate)
        let query = HKSampleQueryDescriptor(predicates:[.sample(type:object,predicate:filter)],sortDescriptors:[])
        return try await query.result(for:store)
    }
    func refreshOne(_ id:String,kind:String,model:Planner,through:Int64? = nil) async {
        guard let object = type(kind),running.insert(id).inserted else { return }
        defer { running.remove(id) }
        let now = Date()
        let last = through.map { Date(timeIntervalSince1970:Double($0)/1000) }
        let start = last.map { $0.daysLater(kind == "sleep" || kind == "period" ? -2 : 0) } ?? now.daysLater(-90)
        do {
            let result = try await samples(object,from:start,to:now)
            var payload = [[String:Any]]()
            for sample in result where sample.sourceRevision.source.bundleIdentifier != Bundle.main.bundleIdentifier {
                var value = ""
                if let quantity = sample as? HKQuantitySample { value = String(quantity.quantity.doubleValue(for:.literUnit(with:.milli))) }
                if let workout = sample as? HKWorkout {
                    value = [.running:"run",.walking:"walk",.cycling:"cycle",.traditionalStrengthTraining:"strength",.functionalStrengthTraining:"strength",.yoga:"yoga",.swimming:"swim"][workout.workoutActivityType] ?? "other"
                }
                if let category = sample as? HKCategorySample {
                    if kind == "sleep" && category.value != HKCategoryValueSleepAnalysis.inBed.rawValue { continue }
                    if kind == "period" {
                        value = [HKCategoryValueMenstrualFlow.none.rawValue:"none",HKCategoryValueMenstrualFlow.light.rawValue:"light",HKCategoryValueMenstrualFlow.medium.rawValue:"medium",HKCategoryValueMenstrualFlow.heavy.rawValue:"heavy"][category.value] ?? "medium"
                    }
                }
                payload.append(["sampleId":sample.uuid.uuidString,"start":Int64(sample.startDate.timeIntervalSince1970*1000),"end":Int64(sample.endDate.timeIntervalSince1970*1000),"value":value])
            }
            if !payload.isEmpty && !Task.isCancelled { model.send("importHealth",["trackerId":id,"samples":payload]) }
        } catch { /* A revoked read permission leaves local entries intact. */ }
    }
    func writeLatest(_ t:Tracker,model:Planner,id:String? = nil) async {
        guard t.healthWrite,let kind = t.starterKind,let object = type(kind),store.authorizationStatus(for:object) == .sharingAuthorized else { return }
        let entries = model.state.tracking.logs(t.id)
        guard let e = entries.first(where:{ $0.source == "manual" && (id == nil || id == $0.id) }) else { return }
        let metadata:[String:Any] = [HKMetadataKeySyncIdentifier:"daylight." + e.id,HKMetadataKeySyncVersion:e.history.count + 1]
        do {
            switch kind {
            case "water":
                guard let amount = e.value("amount").flatMap(Double.init),let field = t.fields.first(where:{ $0.id == "amount" }),let qt = object as? HKQuantityType else { return }
                let ml = amount * (field.unit == "glasses" ? 250 : field.unit == "oz" ? 29.5735 : 1)
                let quantity = HKQuantity(unit:.literUnit(with:.milli),doubleValue:ml)
                try await store.save(HKQuantitySample(type:qt,quantity:quantity,start:e.date,end:e.date,metadata:metadata))
            case "period":
                guard let flow = e.values.first(where:{ $0.fieldId == "flow" })?.choices.first,
                      let category = ["light":HKCategoryValueMenstrualFlow.light,"medium":.medium,"heavy":.heavy][flow],let ct = object as? HKCategoryType else { return }
                var info = metadata
                let recent = Set([Dates.day(e.date.daysLater(-1)),Dates.day(e.date.daysLater(-2))])
                info[HKMetadataKeyMenstrualCycleStart] = flow != "none" && !entries.contains { log in recent.contains(log.day) && log.values.contains { $0.fieldId == "flow" && ["light","medium","heavy"].contains($0.choices.first ?? "") } }
                try await store.save(HKCategorySample(type:ct,value:category.rawValue,start:e.date,end:e.date,metadata:info))
            case "sleep":
                let formatter = Dates.format("yyyy-MM-dd HH:mm")
                formatter.timeZone = TimeZone(identifier:e.zone)
                guard let bed = e.value("bed"),let wake = e.value("wake"),var start = formatter.date(from:e.day+" "+bed),
                      let end = formatter.date(from:e.day+" "+wake),let ct = object as? HKCategoryType else { return }
                if start > end { start = start.daysLater(-1) }
                guard start < end else { return }
                try await store.save(HKCategorySample(type:ct,value:HKCategoryValueSleepAnalysis.inBed.rawValue,start:start,end:end,metadata:metadata))
            case "fitness":
                guard let minutes = e.value("duration").flatMap(Double.init),minutes > 0 else { return }
                let choice = e.values.first { $0.fieldId == "workout" }?.choices.first ?? ""
                let config = HKWorkoutConfiguration()
                config.activityType = ["run":HKWorkoutActivityType.running,"walk":.walking,"cycle":.cycling,"strength":.traditionalStrengthTraining,"yoga":.yoga,"swim":.swimming][choice] ?? .other
                let builder = HKWorkoutBuilder(healthStore:store,configuration:config,device:.local())
                try await builder.beginCollection(at:e.date.addingTimeInterval(-minutes*60))
                try await builder.addMetadata(metadata)
                try await builder.endCollection(at:e.date)
                _ = try await builder.finishWorkout()
            default: break
            }
        } catch { model.error = "Your entry is saved in Daylight. Apple Health could not save a copy." }
    }
}

struct TrackHealthSheet:View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    @Environment(\.scenePhase) var phase
    @State private var t:Tracker
    @State private var busy = false
    @State private var failure = false
    private let original:Tracker
    init(original:Tracker) { _t = State(initialValue:original); self.original = original }
    var body:some View {
        NavigationStack {
            Form {
                Section(t.name) {
                    Toggle("Read from Apple Health",isOn:$t.healthRead)
                    Toggle("Write new manual entries",isOn:$t.healthWrite)
                }
                Text("Reading imports up to 90 days of matching samples. Turning it off keeps existing entries.")
                if !TrackHealth.available { Text("Apple Health is unavailable on this device.") }
                Button("Save") {
                    busy = true
                    Task {
                        defer { busy = false }
                        do {
                            try await model.health.authorize(t,was:original)
                            if model.send("saveTracker",["tracker":t.payload]) {
                                if t.healthRead { await model.health.refreshOne(t.id,kind:t.starterKind ?? "",model:model) }
                                dismiss()
                            }
                        } catch { failure = true }
                    }
                }.disabled(busy || !TrackHealth.available)
            }.navigationTitle("Apple Health").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() } } }
        }.privacyShield(phase)
        .alert("Apple Health",isPresented:$failure) { Button("OK") {} } message: { Text(TrackHealth.denied) }
    }
}
