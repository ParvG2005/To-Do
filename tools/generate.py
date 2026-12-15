#!/usr/bin/env python3
"""Generate or check the Phase 1 Kotlin command schema and held-out fixtures."""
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
VERSION = 1
IRREVERSIBLE = {"deleteNow", "deleteAll"}
DESCRIPTIONS = {
    "createTask": "Create a task with optional steps. Omit the list for Inbox. Use a parent ID for a subtask.",
    "editTask": "Change only the supplied task fields. Use clearDeadline to remove the deadline.",
    "moveTasks": "Move ordered branches together. The position is zero-based. Omit both destination IDs for Inbox.",
    "completeTasks": "Complete or reopen tasks. Confirm before completing unfinished branches.",
    "scheduleTasks": "Set a deadline for one or more tasks. Omit deadline to clear it.",
    "deleteTasks": "After confirmation, move selected tasks and their descendants to Recently Deleted.",
    "tagTasks": "Add tags to selected tasks without removing other tags.",
    "createList": "Create a list. A private list needs device authentication.",
    "editList": "Edit the list, change its position or set its archive status.",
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
ENUMS = {
    "priority": ["none", "low", "medium", "high"],
    "timeFormat": ["system", "12", "24"],
    "appearance": ["system", "light", "dark"],
    "firstWeekday": list(range(8)),
    "lockDelay": [0, 60, 300],
}


def prop(tool, key, kind):
    if kind == "List<String>":
        spec = {"type": "array", "items": TEXT}
        if key == "moreIds":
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
    source = COMMANDS.read_text()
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
            fields[key] = prop(name, key, kind)
            if default is None:
                required.append(key)
        spec = {"$schema": "https://json-schema.org/draft/2020-12/schema", "type": "object",
                "properties": fields, "required": required, "additionalProperties": False}
        if name in {"editTask", "editList", "settings"}:
            spec["minProperties"] = len(required) + 1
        if name == "editTask":
            spec["not"] = {"required": ["deadline", "clearDeadline"], "properties": {"clearDeadline": {"const": True}}}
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
            templates = {item["id"] for item in context.get("templates", [])}
            if any(t["listId"] is not None and t["listId"] not in lists for t in context["tasks"]):
                raise ValueError("Unknown task list")
            if not isinstance(row["expected"], list):
                raise ValueError("Expected an array of commands")
            for call in row["expected"]:
                tool, args = call["tool"], call["arguments"]
                validators[tool].validate(args)
                targets = (lists if tool in {"editList", "deleteList"} else
                           templates if tool in {"applyTemplate", "deleteTemplate", "renameTemplate"} else
                           lists | tasks if tool == "restore" else tasks)
                for key, allowed in [("id", targets), ("parentId", tasks), ("listId", lists), ("from", tasks), ("to", tasks)]:
                    if key in args and args[key] not in allowed:
                        raise ValueError(f"{key} does not come from context")
                if set(args.get("ids", [])) - tasks:
                    raise ValueError("Unknown task")
                if set(args.get("moreIds", [])) - targets or args.get("id") in args.get("moreIds", []):
                    raise ValueError("Unknown or repeated target in bulk operation")
                if "from" in args and args["from"] == args["to"]:
                    raise ValueError("Self dependency")
                if "zone" in args.get("deadline", {}):
                    ZoneInfo(args["deadline"]["zone"])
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
