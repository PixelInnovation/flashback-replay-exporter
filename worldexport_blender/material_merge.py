import bpy
import re

from bpy.types import Mesh
from typing import Iterable


def merge_duplicate_materials(meshes: Iterable[Mesh]):
    base_names: dict[str, list[str]] = {}

    for mesh in meshes:
        for mat in mesh.materials:
            if not mat:
                continue
            base_names.setdefault(get_base_name(mat.name), []).append(mat.name)

    original_variants = {
        bname: _find_original_variant(bname_list)
        for bname, bname_list in base_names.items()
    }

    for mesh in meshes:
        for i, orig in enumerate(mesh.materials):
            if not orig:
                continue
            target_name = original_variants.get(get_base_name(orig.name))
            if target_name and target_name in bpy.data.materials:
                mesh.materials[i] = bpy.data.materials[target_name]


def get_base_name(name: str) -> str:
    """Get the base name of a datablock that has a numeric extension (`mesh.001` -> `mesh`)."""
    match = re.match(r"^(.*?)(\.\d{3})?$", name)
    if match:
        return match.group(1)
    return name


def _find_original_variant(variants: Iterable[str]) -> str:
    """Prefer the name without `.00x`; otherwise return the lowest numbered variant."""
    for variant in variants:
        if not re.search(r"\.\d{3}$", variant):
            return variant

    def suffix_number(variant: str) -> float:
        match = re.search(r"\.(\d{3})$", variant)
        return int(match.group(1)) if match else float("inf")

    return min(variants, key=suffix_number)
