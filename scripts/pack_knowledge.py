#!/usr/bin/env python3
"""Build the offline pack knowledge shipped inside the jar.

Parses the Project Infinity repository (SNBT quest book + KubeJS recipe JSON) into:
  src/main/resources/assets/piagent/knowledge/quests.json
  src/main/resources/assets/piagent/knowledge/pack_recipes.json

Usage:
  python3 scripts/pack_knowledge.py /path/to/Project-Infinity-0.1
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

COLOR = re.compile(r"[&§][0-9a-fklmnorA-FKLMNOR]")
KEY = re.compile(r"\{([^}]+)\}")


class Snbt:
    """Tiny SNBT parser: objects, lists, quoted/bare strings, number suffixes, no commas required."""

    def __init__(self, text: str):
        self.text = text
        self.i = 0

    def parse(self):
        self.ws()
        return self.value()

    def ws(self):
        while self.i < len(self.text) and self.text[self.i] in " \t\r\n":
            self.i += 1

    def value(self):
        self.ws()
        c = self.text[self.i]
        if c == "{":
            return self.obj()
        if c == "[":
            return self.arr()
        if c == '"':
            return self.string()
        return self.bare()

    def obj(self):
        self.i += 1
        out = {}
        while True:
            self.ws()
            if self.i >= len(self.text) or self.text[self.i] == "}":
                self.i += 1
                return out
            if self.text[self.i] == ",":
                self.i += 1
                continue
            key = self.string() if self.text[self.i] == '"' else self.bare(True)
            self.ws()
            if self.i < len(self.text) and self.text[self.i] == ":":
                self.i += 1
            out[key] = self.value()

    def arr(self):
        self.i += 1
        out = []
        self.ws()
        # Typed array: [B; 1b 2b]
        if self.i + 1 < len(self.text) and self.text[self.i] in "BIL" and self.text[self.i + 1] == ";":
            self.i += 2
        while True:
            self.ws()
            if self.i >= len(self.text) or self.text[self.i] == "]":
                self.i += 1
                return out
            if self.text[self.i] == ",":
                self.i += 1
                continue
            out.append(self.value())

    def string(self):
        self.i += 1
        buf = []
        while self.i < len(self.text):
            c = self.text[self.i]
            if c == "\\":
                nxt = self.text[self.i + 1]
                mapping = {"n": "\n", "t": "\t", "r": "\r", '"': '"', "\\": "\\"}
                if nxt == "u":
                    buf.append(chr(int(self.text[self.i + 2:self.i + 6], 16)))
                    self.i += 6
                    continue
                buf.append(mapping.get(nxt, nxt))
                self.i += 2
                continue
            if c == '"':
                self.i += 1
                return "".join(buf)
            buf.append(c)
            self.i += 1
        return "".join(buf)

    def bare(self, as_key=False):
        start = self.i
        while self.i < len(self.text) and self.text[self.i] not in " \t\r\n,]}:":
            self.i += 1
        token = self.text[start:self.i]
        if self.i == start:
            self.i += 1
        if as_key:
            return token
        if token in ("true", "false"):
            return token == "true"
        if re.fullmatch(r"-?\d+(\.\d+)?[bBsSlLfFdD]?", token):
            num = token[:-1] if token[-1] in "bBsSlLfFdD" else token
            return float(num) if "." in num else int(num)
        return token


def load_lang(pack: Path) -> dict:
    lang = {}
    for path in pack.glob("kubejs/assets/*/lang/en_us.json"):
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                lang.update({k: v for k, v in data.items() if isinstance(v, str)})
        except Exception:
            pass
    return lang


def tr(value, lang: dict):
    if not isinstance(value, str):
        return value
    text = KEY.sub(lambda m: lang.get(m.group(1), m.group(0)), value)
    return COLOR.sub("", text).replace("\\n", "\n").strip()


def stack_id(value):
    if isinstance(value, str):
        return value
    if isinstance(value, dict):
        if "id" in value:
            return value["id"]
        if "item" in value and isinstance(value["item"], str):
            return value["item"]
    return None


def task_json(task: dict, lang: dict):
    out = {"type": task.get("type", "unknown")}
    for key in ("item", "tag", "fluid", "entity", "dimension", "biome", "structure", "advancement", "stat"):
        if key in task:
            val = task[key]
            sid = stack_id(val)
            out[key] = sid if sid else val
    for key in ("count", "amount", "xp", "value", "max_progress"):
        if key in task:
            out[key] = task[key]
    if "title" in task:
        out["title"] = tr(task["title"], lang)
    if "item" in out and isinstance(out["item"], str) and out["item"] == "itemfilters:or":
        items = []
        val = task.get("item")
        if isinstance(val, dict) and isinstance(val.get("tag"), dict):
            for entry in val["tag"].get("items", []):
                sid = stack_id(entry)
                if sid:
                    items.append(sid)
        if items:
            out["items"] = items
    return out


def build_quests(pack: Path, lang: dict):
    chapter_dir = pack / "config/ftbquests/quests/chapters"
    groups = {}
    groups_file = pack / "config/ftbquests/quests/chapter_groups.snbt"
    if groups_file.exists():
        data = Snbt(groups_file.read_text(encoding="utf-8")).parse()
        for group in data.get("chapter_groups", []):
            groups[group.get("id")] = tr(group.get("title", ""), lang)

    chapters = []
    total = 0
    for path in sorted(chapter_dir.glob("*.snbt")):
        try:
            data = Snbt(path.read_text(encoding="utf-8")).parse()
        except Exception as exc:
            print(f"skip {path.name}: {exc}")
            continue
        quests = []
        for quest in data.get("quests", []):
            q = {
                "id": quest.get("id"),
                "title": tr(quest.get("title", ""), lang),
                "deps": [str(dep) for dep in quest.get("dependencies", [])],
            }
            if quest.get("subtitle"):
                q["subtitle"] = tr(quest["subtitle"], lang)
            desc = quest.get("description", [])
            if isinstance(desc, str):
                desc = [desc]
            q["description"] = [tr(line, lang) for line in desc if isinstance(line, str) and tr(line, lang)]
            q["tasks"] = [task_json(t, lang) for t in quest.get("tasks", []) if isinstance(t, dict)]
            rewards = []
            for reward in quest.get("rewards", []):
                if not isinstance(reward, dict):
                    continue
                r = {"type": reward.get("type", "unknown")}
                sid = stack_id(reward.get("item"))
                if sid:
                    r["item"] = sid
                for key in ("count", "xp", "table_id", "choice"):
                    if key in reward:
                        r[key] = reward[key]
                rewards.append(r)
            q["rewards"] = rewards
            if "icon" in quest:
                icon = quest["icon"]
                q["icon"] = stack_id(icon) or icon
            q["x"] = quest.get("x", 0)
            q["y"] = quest.get("y", 0)
            for key in ("optional", "hidden", "shape", "size"):
                if key in quest:
                    q[key] = quest[key]
            quests.append(q)
        total += len(quests)
        chapter = {
            "id": data.get("id"),
            "filename": path.stem,
            "title": tr(data.get("title", path.stem), lang),
            "group": groups.get(data.get("group"), data.get("group", "")),
            "order": data.get("order_index", 0),
            "icon": stack_id(data.get("icon")) or data.get("icon"),
            "quests": quests,
        }
        chapters.append(chapter)

    chapters.sort(key=lambda c: (c.get("order", 0), c.get("title", "")))
    return {
        "generated_by": "scripts/pack_knowledge.py",
        "pack": "Project Infinity 0.1",
        "count": total,
        "chapters": chapters,
    }


def collect_recipe(path: Path):
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return None
    if not isinstance(data, dict):
        return None
    out = []
    for key in ("result", "output", "outputs", "results"):
        val = data.get(key)
        if isinstance(val, list):
            out.extend(v for v in val if isinstance(v, (str, dict)))
        elif isinstance(val, (str, dict)):
            out.append(val)
    if not out and isinstance(data.get("display"), dict):
        out.append(data["display"])
    if not out and isinstance(data.get("drops"), list):
        out.extend(d for d in data["drops"] if isinstance(d, (str, dict)))
    if not out:
        return None
    primary = out[0]
    output_id = stack_id(primary) or primary.get("fluid") if isinstance(primary, dict) else stack_id(primary)
    if not output_id:
        return None
    fluid = isinstance(primary, dict) and "fluid" in primary
    count = 1
    if isinstance(primary, dict):
        for key in ("count", "amount", "Count"):
            if isinstance(primary.get(key), (int, float)):
                count = int(primary[key])
                break

    inputs = []

    def add(value):
        if isinstance(value, str):
            inputs.append(value)
        elif isinstance(value, dict):
            sid = stack_id(value)
            if sid:
                inputs.append(sid)
            elif isinstance(value.get("tag"), str):
                inputs.append("#" + value["tag"])
            elif isinstance(value.get("fluid"), str):
                inputs.append(value["fluid"])
        elif isinstance(value, list):
            for item in value:
                add(item)

    for key in ("ingredients", "inputs", "input", "ingredient", "template", "base", "addition", "catalyst",
                "higher_input", "lower_input", "seed", "soil"):
        add(data.get(key))
    if isinstance(data.get("key"), dict):
        for value in data["key"].values():
            add(value)
    outputs = []
    for entry in out:
        if isinstance(entry, dict) and isinstance(entry.get("fluid"), str):
            outputs.append(entry["fluid"])
        else:
            sid = stack_id(entry)
            if sid:
                outputs.append(sid)
    recipe = {
        "id": f"{path.parent.name}/{path.stem}",
        "type": data.get("type", "unknown"),
        "output": output_id,
        "count": count,
        "inputs": [x for x in dict.fromkeys(inputs) if x],
    }
    if fluid:
        recipe["fluid"] = True
    if len(outputs) > 1:
        recipe["outputs"] = outputs
    return recipe


def build_recipes(pack: Path):
    files = list(pack.glob("kubejs/data/**/recipes/**/*.json"))
    files += list(pack.glob("kubejs/server_scripts/mods_recipes/**/*.json"))
    recipes = []
    seen = set()
    for path in sorted(set(files)):
        recipe = collect_recipe(path)
        if recipe and recipe["id"] not in seen:
            seen.add(recipe["id"])
            recipes.append(recipe)
    return {"count": len(recipes), "recipes": recipes}


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        raise SystemExit(2)
    pack = Path(sys.argv[1]).expanduser().resolve()
    out_dir = Path(__file__).resolve().parent.parent / "src/main/resources/assets/piagent/knowledge"
    out_dir.mkdir(parents=True, exist_ok=True)
    lang = load_lang(pack)
    quests = build_quests(pack, lang)
    recipes = build_recipes(pack)
    (out_dir / "quests.json").write_text(json.dumps(quests, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    (out_dir / "pack_recipes.json").write_text(json.dumps(recipes, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"quests: {quests['count']} in {len(quests['chapters'])} chapters")
    print(f"recipes: {recipes['count']}")
    print(f"written to {out_dir}")


if __name__ == "__main__":
    main()
