import json
import os

from ..replay_types import ReplayImportContext
from .captured_entity import CapturedEntity


def _parse_ranges(raw_list) -> list[tuple[int, int]]:
    out: list[tuple[int, int]] = []
    if not isinstance(raw_list, list):
        return out
    for item in raw_list:
        if isinstance(item, list) and len(item) >= 2:
            out.append((int(item[0]), int(item[1])))
    return out


def import_entities(context: ReplayImportContext):
    dir = context.replay_root

    json_path = os.path.join(dir, 'entities.json')
    if not os.path.exists(json_path):
        return

    with open(json_path, 'r', encoding='utf-8') as file:
        entity_json: dict[str, dict[str, str]] = json.load(file)

    effects_map: dict[str, dict] = {}
    effects_path = os.path.join(dir, 'entity_effects.json')
    if os.path.exists(effects_path):
        try:
            with open(effects_path, 'r', encoding='utf-8') as ef:
                effects_map = json.load(ef) or {}
        except Exception as e:
            print(f"Warning: failed to load entity_effects.json: {e}")

    num_ents = len(entity_json)
    for i, (name, parents) in enumerate(entity_json.items(), start=1):
        print(f"Importing entity {i}/{num_ents} ({name})")
        entity = CapturedEntity(name)
        entity.parents = parents

        eff = effects_map.get(name)
        if isinstance(eff, dict):
            entity.hurt_ranges = _parse_ranges(eff.get('hurt'))
            entity.white_ranges = _parse_ranges(eff.get('white'))

        try:
            entity.load(dir, context)
            entity.apply_animation(context)
        except Exception as e:
            print(f"Failed to import entity '{name}': {e}")
