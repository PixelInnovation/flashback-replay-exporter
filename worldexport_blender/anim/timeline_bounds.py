from dataclasses import dataclass
from typing import Iterable
from .curve_types import CurveLike, AnimationProvider


@dataclass
class TimelineRange:
    start_tick: int
    """The first tick in the range, inclusive."""

    length: int
    """The length of the range in ticks."""

    @property
    def end_tick(self) -> int:
        """The last tick in the range, exclusive."""
        return self.start_tick + self.length

    def contains(self, other: 'TimelineRange') -> bool:
        """Ensure that `other` fits completely within `[self.start_tick, self.end_tick]`."""
        return self.start_tick <= other.start_tick and other.end_tick <= self.end_tick

    @staticmethod
    def min_max(start_tick: int, end_tick: int) -> 'TimelineRange':
        return TimelineRange(start_tick, max(0, end_tick - start_tick))

    @staticmethod
    def from_curve(curve: CurveLike) -> 'TimelineRange':
        return TimelineRange(curve.tick_offset, curve.length)


def get_range_bounds(ranges: Iterable[TimelineRange]) -> TimelineRange:
    """Return a timeline range that spans all of the supplied ranges."""
    init = False
    min_val = 0
    max_val = 0

    for r in ranges:
        if not init or r.start_tick < min_val:
            min_val = r.start_tick
        if not init or r.end_tick > max_val:
            max_val = r.end_tick
        init = True

    return TimelineRange.min_max(min_val, max_val)


def get_part_bounds(curves: Iterable[CurveLike]) -> TimelineRange:
    return get_range_bounds(TimelineRange.from_curve(curve) for curve in curves)


def get_entity_bounds(ent_curves: Iterable[Iterable[CurveLike]]) -> TimelineRange:
    return get_range_bounds(get_part_bounds(c) for c in ent_curves)


def get_animation_bounds(entities: Iterable[AnimationProvider]) -> TimelineRange:
    return get_range_bounds(get_entity_bounds(e.get_curves().values()) for e in entities)


def merge_ranges(ranges: Iterable[TimelineRange]) -> list[TimelineRange]:
    """Merge overlapping or adjacent ranges into discrete timeline ranges."""
    res = _merge_overlap([[r.start_tick, r.end_tick] for r in ranges])
    return [TimelineRange.min_max(l[0], l[1]) for l in res]


def _merge_overlap(arr: list[list[int]]) -> list[list[int]]:
    if not arr:
        return []

    arr.sort()
    res: list[list[int]] = [arr[0]]

    for i in range(1, len(arr)):
        last = res[-1]
        curr = arr[i]
        if curr[0] <= last[1]:
            last[1] = max(last[1], curr[1])
        else:
            res.append(curr)

    return res
