#!/usr/bin/env python3
"""Generate or check the Kotlin assistant command schema and held-out fixtures."""
from argparse import ArgumentParser
from collections import Counter
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo
import json
import re
import sys

from jsonschema import Draft202012Validator, FormatChecker

HERE = Path(__file__).resolve().parent
COMMANDS = HERE.parent / "shared/core/src/commonMain/kotlin/daylight/core/Commands.kt"
VERSION = 5
IRREVERSIBLE = {"deleteNow", "deleteAll", "forgetMemory", "forgetAll"}
DESCRIPTIONS = {
    "createTask": "Create a task with optional steps. Omit the list for Inbox. Use a parent ID for a subtask. Use prerequisiteIds for exact task IDs, never titles.",
    "editTask": "Change only the supplied task fields. Use clearDeadline to remove the deadline.",
    "moveTasks": "Move ordered branches together. The position is zero-based. Omit both destination IDs for Inbox.",
    "completeTasks": "Complete or reopen tasks. Confirm before completing unfinished branches.",
    "scheduleTasks": "Set a deadline for one or more tasks. Omit deadline to clear it.",
    "deleteTasks": "After confirmation, move selected tasks and their descendants to Recently Deleted.",
    "tagTasks": "Add tags to selected tasks without removing other tags.",
    "createList": "Create a list. A private list needs device authentication.",
    "editList": "Edit the list, change its position or set its archive status. Position is zero-based within active lists of the same privacy.",
    "deleteList": "After confirmation, move a list and its contents to Recently Deleted.",
    "restore": "Restore a deleted task branch or deleted list.",
    "saveTemplate": "Save the task and nested steps as a reusable template.",
    "applyTemplate": "Copy a template with fresh IDs into a list or Inbox, anchored to a date.",
    "deleteTemplate": "After confirmation, remove a template without changing existing copies.",
    "renameTemplate": "Give an existing template a new name.",
    "savePreset": "Save a task setup as a preset. The app obtains any replacement confirmation.",
    "renameTag": "Rename a tag across tasks.",
    "deleteTag": "After confirmation, remove the tag from all tasks. Keep the tasks.",
    "addDependency": "Make the task identified by from a prerequisite of the task identified by to.",
    "removeDependency": "Remove a prerequisite link from one task to another.",
    "settings": "Update the given preferences only. Weekday 1 is Sunday, 7 is Saturday and 0 uses system settings.",
    "scheduleBlocks": "Reserve time for the selected tasks without changing deadlines. Omit time for all-day blocks.",
    "editBlock": "Change a work block, preserving its ID. Supply the occurrence for one or future changes.",
    "deleteBlock": "Remove one work block without deleting its task. Scope may be one, future or all.",
    "setRepeat": "Start or update a repeat schedule. Omit repeatRule to stop repeating.",
    "pauseSeries": "Pause a repeating task or resume it without making up missed dates.",
    "editOccurrence": "Complete, cancel, skip, reopen or postpone one occurrence using its original ID.",
    "saveRange": "Create a named fixed or rolling planning range. An existing ID updates that range.",
    "deleteRange": "Remove a saved planning range without changing its tasks.",
    "editMemory": "Change a local suggestion or preset. Pinning a suggestion unmutes it.",
    "dismissSuggestion": "Record one explicit dismissal of a suggestion without deleting the preset.",
    "saveAlert": "Add or update a task alert. For standalone reminders supply an absolute instant and zone.",
    "deleteAlert": "Remove one identified alert and keep the task and its other alerts.",
    "setReady": "Enable or disable the alert when a blocked task is ready to start.",
    "alertDefaults": "Replace notification defaults for new items. Preserve unchanged preferences from context.",
    "saveTracker": "Create a tracker or update one by ID. Keep existing field IDs when editing. System-managed history is omitted.",
    "deleteTracker": "After confirmation, move one tracker with its entries to Recently Deleted.",
    "logEntry": "Record tracker fields using an existing schema. Edit an entry by ID. Use quick only for eligible count or yes/no trackers.",
    "deleteEntry": "After confirmation, move an individual tracker entry to Recently Deleted.",
    "linkTracker": "Record the specified values when a task finishes. Omit trackerId to unlink it.",
    "excuseDays": "Exclude a date interval from streak calculations for one tracker or all trackers.",
    "removeExcuse": "Remove one excused date interval and recalculate affected streaks.",
    "importHealth": "Import only exact samples already provided by an authorized device integration. Never fabricate health records.",
    "undo": "Undo the most recent reversible command.",
    "redo": "Reapply the most recently undone command.",
}

TEXT = {"type": "string", "pattern": r"\S"}
DAY = {"type": "string", "format": "date", "pattern": r"^\d{4}-\d\d-\d\d$"}
DEADLINE = {
    "type": "object", "additionalProperties": False, "required": ["date"],
    "properties": {
        "date": DAY,
        "time": {"type": "string", "pattern": r"^(?:[01]\d|2[0-3]):[0-5]\d$"},
        "zone": {**TEXT, "description": "IANA time zone of the timed deadline."},
    },
    "dependentRequired": {"zone": ["time"]},
}
TIME = DEADLINE["properties"]["time"]
WEEKDAYS = {"type": "array", "uniqueItems": True, "items": {"type": "integer", "minimum": 1, "maximum": 7}}
DURATION = {"type": "integer", "minimum": 1, "maximum": 525600}
BLOCK = {
    "type": "object", "additionalProperties": False, "required": ["date"],
    "properties": {**DEADLINE["properties"], "durationMin": DURATION, "days": {"type": "integer", "minimum": 1, "maximum": 366}},
    "dependentRequired": {"zone": ["time"]},
}
REPEAT = {
    "type": "object", "additionalProperties": False, "required": ["frequency", "startDate"],
    "properties": {
        "frequency": {"enum": ["daily", "weekly", "monthly", "yearly"]}, "startDate": DAY,
        "interval": {"type": "integer", "minimum": 1, "maximum": 9999}, "weekdays": WEEKDAYS,
        "monthDay": {"type": "integer", "minimum": 1, "maximum": 31}, "nth": {"enum": [-1, 1, 2, 3, 4, 5]},
        "times": {"type": "array", "items": TIME, "uniqueItems": True}, "until": DAY,
        "count": {"type": "integer", "minimum": 1}, "zone": TEXT, "skipWeekends": {"type": "boolean"},
        "pauses": {"type": "array", "items": {"type": "object", "additionalProperties": False,
                   "properties": {"start": DAY, "end": DAY}, "required": ["start"]}},
    },
    "allOf": [
        {"not": {"required": ["count", "until"]}},
        {"not": {"required": ["monthDay", "nth"]}},
        {"if": {"required": ["nth"]}, "then": {"required": ["weekdays"],
         "properties": {"weekdays": {"minItems": 1, "maxItems": 1}, "frequency": {"const": "monthly"}}}},
    ],
}
OFFSET = {"type": "integer", "minimum": -525600, "maximum": 525600}
ALERT = {
    "type": "object", "additionalProperties": False,
    "properties": {
        "id": TEXT, "anchor": {"enum": ["none", "deadline", "block", "occurrence"]},
        "blockId": TEXT, "offsetMin": OFFSET, "daysBefore": {"type": "integer", "minimum": 0, "maximum": 3650},
        "time": TIME, "epochMillis": {"type": "integer"}, "zone": TEXT, "kind": {"const": "normal"},
    },
    "allOf": [
        {"if": {"properties": {"anchor": {"const": "none"}}},
         "then": {"required": ["epochMillis", "zone"],
                  "properties": {"offsetMin": {"const": 0}, "daysBefore": {"const": 0}, "time": False}},
         "else": {"properties": {"epochMillis": False}}},
        {"if": {"required": ["blockId"]}, "then": {"required": ["anchor"], "properties": {"anchor": {"const": "block"}}}},
        {"if": {"required": ["offsetMin"], "properties": {"offsetMin": {"not": {"const": 0}}}},
         "then": {"properties": {"daysBefore": {"const": 0}, "time": False}}},
    ],
}
def record(fields, required=()):
    return {"type": "object", "additionalProperties": False, "properties": fields, "required": list(required)}


def array(item, minimum=0):
    return {"type": "array", "items": item, "minItems": minimum}


BOOL = {"type": "boolean"}
STR = {"type": "string"}
MILLIS = {"type": "integer"}
TRACK_VALUE = record({"fieldId": TEXT, "value": STR, "choices": array(TEXT)}, ["fieldId"])
TRACK_VALUE["anyOf"] = [{"required": ["value"]}, {"required": ["choices"]}]
TRACK_FIELD = record({
    "id": TEXT, "name": TEXT,
    "type": {"enum": ["number", "duration", "time", "yesNo", "count", "scale", "single", "multi", "text", "derived"]},
    "required": BOOL, "unit": STR, "displayUnit": STR,
    "options": array(record({"id": TEXT, "name": TEXT}, ["id", "name"])),
    "hidden": BOOL, "role": {"enum": ["periodFlow", "medicationTaken", "scheduledTime"]},
    "formula": {"enum": ["sum", "elapsed"]}, "inputs": {**array(TEXT, 2), "uniqueItems": True}, "defaultValue": STR,
}, ["id", "name", "type"])
TRACK_FIELD["if"] = {"properties": {"type": {"const": "derived"}}}
TRACK_FIELD["then"] = {"required": ["formula", "inputs"]}
TRACK_GOAL = record({
    "period": {"enum": ["day", "week", "month", "custom"]}, "target": {"type": "number", "minimum": 0},
    "fieldId": TEXT, "atMost": BOOL, "start": DAY, "end": DAY, "rangeId": TEXT,
}, ["period", "target"])
TRACK_GOAL["allOf"] = [
    {"if": {"properties": {"period": {"const": "custom"}}},
     "then": {"oneOf": [{"required": ["rangeId"]}, {"required": ["start", "end"]}]}},
    {"if": {"properties": {"target": {"const": 0}}}, "then": {"required": ["atMost"], "properties": {"atMost": {"const": True}}}},
]
TRACKER = record({
    "id": TEXT, "name": TEXT, "fields": array(TRACK_FIELD, 1),
    "starterKind": {"enum": ["hobby", "fitness", "period", "food", "water", "sleep", "mood", "medication",
                              "weight", "reading", "meditation", "spending"]},
    "icon": TEXT, "color": {"enum": ["blue", "moss", "purple", "rose", "teal", "slate", "olive"]},
    "isPrivate": BOOL, "checkIn": {"enum": ["auto", "pinned", "hidden"]},
    "goal": TRACK_GOAL,
    "repeatRule": {**REPEAT, "required": ["frequency", "startDate", "times"],
                   "properties": {**REPEAT["properties"], "times": {**array(TIME, 1), "uniqueItems": True}}},
    "alerts": array({**ALERT, "required": ["anchor"], "properties": {**ALERT["properties"], "anchor": {"const": "occurrence"}}}),
    "healthRead": BOOL, "healthWrite": BOOL, "archived": BOOL, "order": {"type": "integer", "minimum": 0},
}, ["name", "fields"])
TRACKER["if"] = {"anyOf": [{"required": [k], "properties": {k: {"const": True}}} for k in ("healthRead", "healthWrite")]}
TRACKER["then"] = {"required": ["starterKind"], "properties": {"starterKind": {"enum": ["fitness", "period", "water", "sleep"]}}}
SAMPLE = record({"sampleId": TEXT, "start": MILLIS, "end": MILLIS, "value": TEXT, "own": BOOL},
                ["sampleId", "start", "end", "value"])
ENUMS = {
    "priority": ["none", "low", "medium", "high"],
    "timeFormat": ["system", "12", "24"],
    "appearance": ["system", "light", "dark"],
    "firstWeekday": list(range(8)),
    "lockDelay": [0, 60, 300],
}


def prop(tool, key, kind):
    if kind == "Tracker":
        return TRACKER
    if kind == "List<TrackValue>":
        return array(TRACK_VALUE)
    if kind == "List<HealthSample>":
        return array(SAMPLE, 1)
    if kind == "Long":
        return MILLIS
    if tool == "excuseDays" and key in {"start", "end"}:
        return DAY
    if tool == "excuseDays" and key == "note":
        return STR
    if kind == "Alert":
        return ALERT
    if kind == "List<Alert>":
        spec = {**ALERT, "properties": {**ALERT["properties"], "id": False, "blockId": False}}
        if tool == "editMemory":
            spec = {**spec, "required": ["anchor"], "properties": {**spec["properties"], "anchor": {"enum": ["block", "deadline", "occurrence"]}}}
        return {"type": "array", "items": spec, "uniqueItems": True}
    if tool == "alertDefaults":
        if key in {"timedMin", "blockMin", "recurringMin"}:
            return {"anyOf": [OFFSET, {"type": "null"}]}
        if key in {"dateTime", "allDayTime"}:
            return {"anyOf": [TIME, {"type": "null"}]}
        if key in {"quietFrom", "quietTo"}:
            return TIME
    if kind == "WorkBlock":
        if tool == "editBlock":
            return {**BLOCK, "properties": {**BLOCK["properties"], "id": TEXT}, "required": ["date", "id"]}
        return BLOCK
    if kind == "RepeatRule":
        return REPEAT
    if key == "weekdays":
        return WEEKDAYS
    if key == "capacity":
        return {"type": "array", "minItems": 7, "maxItems": 7,
                "items": {"type": "integer", "minimum": 0, "maximum": 1440}}
    if key == "scope":
        return {"enum": ["all", "future"] if tool == "setRepeat" else ["all", "future", "one"]}
    if key == "status" and tool == "editOccurrence":
        return {"enum": ["open", "done", "canceled", "skipped", "postponed"]}
    if key == "clear" and tool == "editMemory":
        return {"type": "array", "uniqueItems": True,
                "items": {"enum": ["listId", "timeOfDay", "durationMin", "repeatRule"]}}
    if key == "timeOfDay":
        return TIME
    if key == "durationMin":
        return DURATION
    if key == "rollingDays":
        return {"type": "integer", "minimum": 2, "maximum": 92}
    if (key in {"start", "end"} and tool == "saveRange") or key == "anchor":
        return DAY
    if key == "overrideBlocked":
        return {"const": False}
    if kind == "List<String>":
        spec = {"type": "array", "items": TEXT}
        if key in {"moreIds", "prerequisiteIds"}:
            spec.update(uniqueItems=True)
        elif key == "ids" or tool == "tagTasks":
            spec.update(minItems=1, uniqueItems=True)
        return spec
    if kind == "Deadline":
        return DEADLINE
    if key == "confirmed":
        # Never let model output stand in for an explicit human confirmation.
        return {"const": False}
    spec = {"String": TEXT, "Int": {"type": "integer", "minimum": 0},
            "Boolean": {"type": "boolean"}}[kind]
    if key == "notes":
        return {"type": "string"}
    if key in ENUMS:
        return {**spec, "enum": ENUMS[key]}
    return spec


def schema():
    """Parse the deliberately small declaration grammar, failing closed on drift."""
    source = "\n".join(path.read_text() for path in sorted(COMMANDS.parent.glob("*.kt"))
                       if "@SerialName(" in path.read_text())
    declarations = re.findall(
        r'@SerialName\("([\w]+)"\)\s+data\s+(?:class|object)\s+\w+\s*(?:\((.*?)\))?\s*:\s*Command\b',
        source, re.S)
    names = [name for name, _ in declarations]
    if (len(declarations) != len(re.findall(r':\s*Command\b', source)) or
            len(set(names)) != len(names) or set(names) != set(DESCRIPTIONS) | IRREVERSIBLE):
        raise ValueError(f"Review new or unsupported Kotlin command declarations: {names}")
    tools = []
    for name, body in declarations:
        if name in IRREVERSIBLE:
            continue
        fields, required = {}, []
        for declaration in body.strip().rstrip(",").split(",") if body else []:
            match = re.fullmatch(r'val\s+(\w+)\s*:\s*([\w<>]+)\??(?:\s*=\s*(.+))?', declaration.strip())
            if not match:
                raise ValueError(f"Unsupported {name} property: {declaration}")
            key, kind, default = match.groups()
            if name == "createTask" and key == "prerequisites":
                # Legacy UI and preset titles are never valid assistant references.
                continue
            fields[key] = prop(name, key, kind)
            if default is None:
                required.append(key)
        spec = {"$schema": "https://json-schema.org/draft/2020-12/schema", "type": "object",
                "properties": fields, "required": required, "additionalProperties": False}
        if name in {"editTask", "editList", "settings", "editMemory"}:
            spec["minProperties"] = len(required) + 1
        if name == "editTask":
            spec["not"] = {"required": ["deadline", "clearDeadline"], "properties": {"clearDeadline": {"const": True}}}
        if "scope" in fields:
            spec["if"] = {"required": ["scope"], "properties": {"scope": {"enum": ["one", "future"]}}}
            spec["then"] = {"required": ["occurrenceId"]}
        if name == "editOccurrence":
            spec["if"] = {"properties": {"status": {"const": "postponed"}}}
            spec["then"] = {"required": ["start"]}
        if name == "saveRange":
            spec["oneOf"] = [
                {"required": ["rollingDays"], "not": {"anyOf": [{"required": ["start"]}, {"required": ["end"]}]}},
                {"required": ["start", "end"], "not": {"required": ["rollingDays"]}},
            ]
        if name == "logEntry":
            spec["dependentRequired"] = {"alertId": ["occurrenceId"], "occurrenceId": ["alertId"]}
            spec["not"] = {"required": ["id", "occurrenceId"]}
        Draft202012Validator.check_schema(spec)
        tools.append({"name": name, "description": DESCRIPTIONS[name], "input_schema": spec})
    return {"version": VERSION, "tools": tools}


def validate_examples(path, validators, frozen, seen):
    totals = Counter()
    for n, raw in enumerate(path.read_text().splitlines(), 1):
        try:
            row = json.loads(raw)
            request = row["request"].strip().casefold()
            if not request or request in seen or row.get("frozen", False) is not frozen:
                raise ValueError("Empty or duplicate request, or wrong split")
            seen.add(request)
            if datetime.fromisoformat(row["clock"]).tzinfo is not None:
                raise ValueError("Expected local clock")
            ZoneInfo(row["timeZone"])
            context = row["context"]
            lists = {item["id"] for item in context["lists"]}
            tasks = {item["id"] for item in context["tasks"]}
            trackers = {t["id"]: t for t in context.get("trackers", [])}
            entries = {e["id"]: e["trackerId"] for e in context.get("entries", [])}
            excuses = {e["id"] for e in context.get("excuses", [])}
            if any(t.get("isPrivate") for t in trackers.values()):
                raise ValueError("Private tracker in model context")
            alerts = {item["id"]: item["taskId"] for item in context.get("alerts", [])}
            memory = {item["id"] for item in context.get("memory", [])}
            ranges = {item["id"] for item in context.get("ranges", [])}
            blocks = {item["id"]: item["taskId"] for item in context.get("blocks", [])}
            occurrences = {item["id"]: item["taskId"] for item in context.get("occurrences", [])}
            templates = {item["id"] for item in context.get("templates", [])}
            if any(t["listId"] is not None and t["listId"] not in lists for t in context["tasks"]):
                raise ValueError("Unknown task list")
            if not isinstance(row["expected"], list):
                raise ValueError("Expected an array of commands")
            for call in row["expected"]:
                tool, args = call["tool"], call["arguments"]
                validators[tool].validate(args)
                targets = (lists if tool in {"editList", "deleteList"} else
                           ranges if tool in {"saveRange", "deleteRange"} else
                           memory if tool in {"editMemory", "dismissSuggestion"} else
                           templates if tool in {"applyTemplate", "deleteTemplate", "renameTemplate"} else
                           set(trackers) if tool == "deleteTracker" else
                           set(entries) if tool in {"logEntry", "deleteEntry"} else
                           excuses if tool == "removeExcuse" else
                           lists | tasks | set(trackers) | set(entries) if tool == "restore" else tasks)
                for key, allowed in [("id", targets), ("parentId", tasks), ("listId", lists), ("from", tasks), ("to", tasks)]:
                    if key in args and args[key] not in allowed:
                        raise ValueError(f"{key} does not come from context")
                if set(args.get("ids", [])) - tasks:
                    raise ValueError("Unknown task")
                if set(args.get("prerequisiteIds", [])) - tasks:
                    raise ValueError("Unknown prerequisite ID")
                if set(args.get("moreIds", [])) - targets or args.get("id") in args.get("moreIds", []):
                    raise ValueError("Unknown or repeated target in bulk operation")
                if "from" in args and args["from"] == args["to"]:
                    raise ValueError("Self dependency")
                if "taskId" in args and args["taskId"] not in tasks:
                    raise ValueError("Unknown task link")
                if "trackerId" in args and args["trackerId"] not in trackers:
                    raise ValueError("Unknown tracker")
                if tool == "logEntry" and "id" in args and entries.get(args["id"]) != args["trackerId"]:
                    raise ValueError("Entry belongs to a different tracker")
                if tool == "excuseDays" and args["end"] < args["start"]:
                    raise ValueError("Invalid date interval")
                if tool == "importHealth":
                    available = context.get("authorizedSamples", [])
                    if not trackers[args["trackerId"]].get("healthRead") or any(v not in available or v["start"] > v["end"] for v in args["samples"]):
                        raise ValueError("Health samples must match authorized device input")
                if tool in {"logEntry", "linkTracker"} and "trackerId" in args:
                    tracker = trackers[args["trackerId"]]
                    fields = {f["id"]: f for f in tracker.get("fields", [])}
                    for value in args.get("values", []):
                        field = fields[value["fieldId"]]
                        options = {opt["id"] for opt in field.get("options", [])}
                        if set(value.get("choices", [])) - options:
                            raise ValueError("Unknown choice in tracker entry")
                    if "occurrenceId" in args and not any(a["id"] == args["alertId"] for a in tracker.get("alerts", [])):
                        raise ValueError("Unknown tracker alert")
                if tool == "saveTracker":
                    tracker = args["tracker"]
                    if "id" in tracker and tracker["id"] not in trackers:
                        raise ValueError("Unknown tracker ID")
                    fields = {f["id"] for f in tracker["fields"]}
                    if len(fields) != len(tracker["fields"]):
                        raise ValueError("Repeated field ID")
                    goal = tracker.get("goal", {})
                    if "fieldId" in goal and goal["fieldId"] not in fields:
                        raise ValueError("Unknown goal field")
                    if "rangeId" in goal and goal["rangeId"] not in ranges:
                        raise ValueError("Unknown custom range")
                    if any(set(field.get("inputs", [])) - fields for field in tracker["fields"]):
                        raise ValueError("Unknown derived target")
                if tool == "deleteAlert" and alerts.get(args["alertId"]) != args["id"]:
                    raise ValueError("Unknown alert for this task")
                if tool == "saveAlert":
                    alert = args["alert"]
                    if "id" in alert and alerts.get(alert["id"]) != args["id"]:
                        raise ValueError("Unknown alert for this task")
                    if "blockId" in alert and blocks.get(alert["blockId"]) != args["id"]:
                        raise ValueError("Unknown alert block")
                if tool == "alertDefaults" and args.get("quiet") and args.get("quietFrom", "22:00") == args.get("quietTo", "07:00"):
                    raise ValueError("Quiet hours must have a nonzero length")
                for alert in args.get("alerts", []) + ([args["alert"]] if "alert" in args else []):
                    if "zone" in alert:
                        ZoneInfo(alert["zone"])
                if "suggestionId" in args and args["suggestionId"] not in memory:
                    raise ValueError("Unknown suggestion")
                if "occurrenceId" in args and tool != "logEntry" and occurrences.get(args["occurrenceId"]) not in ([args["id"]] if "id" in args else args["ids"]):
                    raise ValueError("Unknown occurrence for this task")
                if tool in {"editBlock", "deleteBlock"}:
                    block = args["block"]["id"] if tool == "editBlock" else args["blockId"]
                    if blocks.get(block) != args["id"]:
                        raise ValueError("Unknown work block for this task")
                if tool == "saveRange" and "start" in args:
                    span = datetime.fromisoformat(args["end"]) - datetime.fromisoformat(args["start"])
                    if not 1 <= span.days <= 91:
                        raise ValueError("A range must include 2 to 92 days")
                for key in ("deadline", "block", "repeatRule", "start"):
                    value = args.get(key)
                    if isinstance(value, dict) and "zone" in value:
                        ZoneInfo(value["zone"])
                totals[tool] += 1
        except Exception as error:
            raise ValueError(f"{path}:{n}: {error}") from error
    minimum = 5 if frozen else 20
    for name in validators:
        if totals[name] < minimum:
            raise ValueError(f"{path} has fewer than {minimum} examples for {name}")
    return sum(totals.values())


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Fail on drift without writing files")
    options = parser.parse_args()
    content = schema()
    path = HERE / f"schema-v{VERSION}.json"
    if options.check:
        if json.loads(path.read_text()) != content:
            sys.exit("Schema drift. Bump the version when changing the command contract.")
    else:
        path.write_text(json.dumps(content, indent=2) + "\n")
    validators = {item["name"]: Draft202012Validator(item["input_schema"], format_checker=FormatChecker())
                  for item in content["tools"]}
    seen = set()
    counts = [validate_examples(HERE / "examples" / file, validators, frozen, seen)
              for file, frozen in [("bank.jsonl", False), ("eval.jsonl", True)]]
    print(f"{len(validators)} undoable tools, {counts[0]} bank calls, {counts[1]} held-out calls validated.")


if __name__ == "__main__":
    main()
