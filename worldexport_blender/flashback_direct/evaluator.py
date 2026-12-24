"""Pure-Python Flashback EditorState evaluator producing `.replay` v2.3 `camera.json` dicts.

Faithfully evaluates all Flashback camera, FOV, orbit, entity-tracking, camera-shake,
speed, timelapse, freeze, and time-of-day tracks with exact RealTimeMapping and
Decimal128 tick scheduling.
"""

from bisect import bisect_right
from decimal import Decimal, localcontext
import math
from typing import Any

from mathutils import Quaternion, Vector

from . import splines
from .fast_noise_lite import FastNoiseLite2D
from .zip_reader import EntityPoseSample, FlashbackRecording

MIN_TICKRATE = 0.001

ASPECT_RESOLUTIONS: dict[str, tuple[int, int]] = {
    'ASPECT_16_9': (1920, 1080),
    'ASPECT_9_16': (1080, 1920),
    'ASPECT_240_1': (1920, 800),
    'ASPECT_1_1': (1920, 1920),
    'ASPECT_4_3': (1600, 1200),
    'ASPECT_3_2': (2160, 1440),
}

# Maps Flashback track `keyframeType` to its change-class group for precedence resolution
_TRACK_CHANGE_GROUP: dict[str, str] = {
    'CAMERA': 'camera_pos',
    'CAMERA_ORBIT': 'camera_orbit',
    'TRACK_ENTITY': 'track_entity',
    'FOV': 'fov',
    'CAMERA_SHAKE': 'camera_shake',
    'SPEED': 'tickrate',
    'TIMELAPSE': 'tickrate',
    'TIME_OF_DAY': 'time_of_day',
    'FREEZE': 'freeze',
}


def _sorted_track_keyframes(track: dict[str, Any]) -> tuple[list[int], list[dict[str, Any]]]:
    raw = track.get('keyframesByTick') or {}
    items = sorted(((int(k), v) for k, v in raw.items()), key=lambda pair: pair[0])
    return [k for k, _ in items], [v for _, v in items]


def _kf_interp(kf: dict[str, Any]) -> str:
    return str(kf.get('interpolation_type') or 'SMOOTH')


def _kf_sides(kf: dict[str, Any]) -> tuple[str, str]:
    return splines.INTERP_SIDES.get(_kf_interp(kf), ('SMOOTH', 'SMOOTH'))


def _vec3(arr: Any, default: splines.Vec3 = (0.0, 0.0, 0.0)) -> splines.Vec3:
    if isinstance(arr, (list, tuple)) and len(arr) >= 3:
        return (float(arr[0]), float(arr[1]), float(arr[2]))
    return default


def _create_change(track_type: str, kf: dict[str, Any]) -> dict[str, Any]:
    if track_type == 'CAMERA':
        return {
            'kind': 'camera_pos',
            'position': _vec3(kf.get('position')),
            'yaw': float(kf.get('yaw', 0.0)),
            'pitch': float(kf.get('pitch', 0.0)),
            'roll': float(kf.get('roll', 0.0)),
        }
    if track_type == 'CAMERA_ORBIT':
        return {
            'kind': 'camera_orbit',
            'center': _vec3(kf.get('center')),
            'distance': float(kf.get('distance', 5.0)),
            'yaw': float(kf.get('yaw', 0.0)),
            'pitch': float(kf.get('pitch', 0.0)),
        }
    if track_type == 'TRACK_ENTITY':
        return {
            'kind': 'track_entity',
            'target': str(kf.get('target', '')),
            'bodyPart': str(kf.get('bodyPart', 'HEAD')),
            'yawOffset': float(kf.get('yawOffset', 0.0)),
            'pitchOffset': float(kf.get('pitchOffset', 0.0)),
            'positionOffset': _vec3(kf.get('positionOffset')),
            'viewOffset': _vec3(kf.get('viewOffset')),
            'roll': float(kf.get('roll', 0.0)),
        }
    if track_type == 'FOV':
        return {'kind': 'fov', 'fov': float(kf.get('fov', 70.0))}
    if track_type == 'CAMERA_SHAKE':
        return {
            'kind': 'camera_shake',
            'frequencyX': float(kf.get('frequencyX', 1.0)),
            'amplitudeX': float(kf.get('amplitudeX', 0.0)),
            'frequencyY': float(kf.get('frequencyY', 1.0)),
            'amplitudeY': float(kf.get('amplitudeY', 0.0)),
        }
    if track_type == 'SPEED':
        return {'kind': 'tickrate', 'tickrate': float(kf.get('tickrate', 20.0))}
    if track_type == 'TIME_OF_DAY':
        return {'kind': 'time_of_day', 'time': int(kf.get('time', 6000))}
    if track_type == 'FREEZE':
        return {
            'kind': 'freeze',
            'freeze': bool(kf.get('freeze', False)),
            'freezeDelay': int(kf.get('freezeDelay', 0)),
        }
    return {'kind': 'unknown'}


def _interp_change(a: dict[str, Any], b: dict[str, Any], t: float) -> dict[str, Any]:
    if a is b or t <= 0.0:
        return a
    if t >= 1.0:
        return b
    kind = a['kind']
    if kind != b['kind']:
        return a
    if kind == 'camera_pos':
        return {
            'kind': 'camera_pos',
            'position': splines.lerp_vec3(a['position'], b['position'], t),
            'yaw': splines.lerp_angle(a['yaw'], b['yaw'], t),
            'pitch': splines.lerp_angle(a['pitch'], b['pitch'], t),
            'roll': splines.lerp_angle(a['roll'], b['roll'], t),
        }
    if kind == 'camera_orbit':
        return {
            'kind': 'camera_orbit',
            'center': splines.lerp_vec3(a['center'], b['center'], t),
            'distance': splines.lerp(a['distance'], b['distance'], t),
            'yaw': splines.lerp(a['yaw'], b['yaw'], t),
            'pitch': splines.lerp(a['pitch'], b['pitch'], t),
        }
    if kind == 'track_entity':
        return {
            'kind': 'track_entity',
            'target': a['target'] if t < 0.5 else b['target'],
            'bodyPart': a['bodyPart'] if t < 0.5 else b['bodyPart'],
            'yawOffset': splines.lerp(a['yawOffset'], b['yawOffset'], t),
            'pitchOffset': splines.lerp(a['pitchOffset'], b['pitchOffset'], t),
            'positionOffset': splines.lerp_vec3(a['positionOffset'], b['positionOffset'], t),
            'viewOffset': splines.lerp_vec3(a['viewOffset'], b['viewOffset'], t),
            'roll': splines.lerp_angle(a['roll'], b['roll'], t),
        }
    if kind == 'fov':
        fa = splines.fov_to_focal_length(a['fov'])
        fb = splines.fov_to_focal_length(b['fov'])
        return {'kind': 'fov', 'fov': splines.focal_length_to_fov(splines.lerp(fa, fb, t))}
    if kind == 'camera_shake':
        return {
            'kind': 'camera_shake',
            'frequencyX': splines.lerp(a['frequencyX'], b['frequencyX'], t),
            'amplitudeX': splines.lerp(a['amplitudeX'], b['amplitudeX'], t),
            'frequencyY': splines.lerp(a['frequencyY'], b['frequencyY'], t),
            'amplitudeY': splines.lerp(a['amplitudeY'], b['amplitudeY'], t),
        }
    if kind == 'tickrate':
        return {'kind': 'tickrate', 'tickrate': splines.lerp(a['tickrate'], b['tickrate'], t)}
    if kind == 'time_of_day':
        return {'kind': 'time_of_day', 'time': int(round(splines.lerp(float(a['time']), float(b['time']), t)))}
    if kind == 'freeze':
        return a
    return a


def _smooth_change(
    track_type: str,
    k0: dict[str, Any], k1: dict[str, Any], k2: dict[str, Any], k3: dict[str, Any],
    rt0: float, rt1: float, rt2: float, rt3: float, amount: float,
) -> dict[str, Any]:
    t1 = rt1 - rt0
    t2 = rt2 - rt0
    t3 = rt3 - rt0

    if track_type == 'CAMERA':
        return {
            'kind': 'camera_pos',
            'position': splines.catmull_rom_position(
                _vec3(k0.get('position')), _vec3(k1.get('position')),
                _vec3(k2.get('position')), _vec3(k3.get('position')), t1, t2, t3, amount
            ),
            'yaw': splines.catmull_rom_degrees(
                float(k0.get('yaw', 0.0)), float(k1.get('yaw', 0.0)),
                float(k2.get('yaw', 0.0)), float(k3.get('yaw', 0.0)), t1, t2, t3, amount
            ),
            'pitch': splines.catmull_rom_degrees(
                float(k0.get('pitch', 0.0)), float(k1.get('pitch', 0.0)),
                float(k2.get('pitch', 0.0)), float(k3.get('pitch', 0.0)), t1, t2, t3, amount
            ),
            'roll': splines.catmull_rom_degrees(
                float(k0.get('roll', 0.0)), float(k1.get('roll', 0.0)),
                float(k2.get('roll', 0.0)), float(k3.get('roll', 0.0)), t1, t2, t3, amount
            ),
        }
    if track_type == 'CAMERA_ORBIT':
        return {
            'kind': 'camera_orbit',
            'center': splines.catmull_rom_position(
                _vec3(k0.get('center')), _vec3(k1.get('center')),
                _vec3(k2.get('center')), _vec3(k3.get('center')), t1, t2, t3, amount
            ),
            'distance': splines.catmull_rom_value(
                float(k0.get('distance', 5.0)), float(k1.get('distance', 5.0)),
                float(k2.get('distance', 5.0)), float(k3.get('distance', 5.0)), t1, t2, t3, amount
            ),
            'yaw': splines.catmull_rom_value(
                float(k0.get('yaw', 0.0)), float(k1.get('yaw', 0.0)),
                float(k2.get('yaw', 0.0)), float(k3.get('yaw', 0.0)), t1, t2, t3, amount
            ),
            'pitch': splines.catmull_rom_value(
                float(k0.get('pitch', 0.0)), float(k1.get('pitch', 0.0)),
                float(k2.get('pitch', 0.0)), float(k3.get('pitch', 0.0)), t1, t2, t3, amount
            ),
        }
    if track_type == 'TRACK_ENTITY':
        chosen = k1 if amount < 0.5 else k2
        return {
            'kind': 'track_entity',
            'target': str(chosen.get('target', '')),
            'bodyPart': str(chosen.get('bodyPart', 'HEAD')),
            'yawOffset': splines.catmull_rom_value(
                float(k0.get('yawOffset', 0.0)), float(k1.get('yawOffset', 0.0)),
                float(k2.get('yawOffset', 0.0)), float(k3.get('yawOffset', 0.0)), t1, t2, t3, amount
            ),
            'pitchOffset': splines.catmull_rom_value(
                float(k0.get('pitchOffset', 0.0)), float(k1.get('pitchOffset', 0.0)),
                float(k2.get('pitchOffset', 0.0)), float(k3.get('pitchOffset', 0.0)), t1, t2, t3, amount
            ),
            'positionOffset': splines.catmull_rom_position(
                _vec3(k0.get('positionOffset')), _vec3(k1.get('positionOffset')),
                _vec3(k2.get('positionOffset')), _vec3(k3.get('positionOffset')), t1, t2, t3, amount
            ),
            'viewOffset': splines.catmull_rom_position(
                _vec3(k0.get('viewOffset')), _vec3(k1.get('viewOffset')),
                _vec3(k2.get('viewOffset')), _vec3(k3.get('viewOffset')), t1, t2, t3, amount
            ),
            'roll': splines.catmull_rom_degrees(
                float(k0.get('roll', 0.0)), float(k1.get('roll', 0.0)),
                float(k2.get('roll', 0.0)), float(k3.get('roll', 0.0)), t1, t2, t3, amount
            ),
        }
    if track_type == 'FOV':
        fl = splines.catmull_rom_value(
            splines.fov_to_focal_length(float(k0.get('fov', 70.0))),
            splines.fov_to_focal_length(float(k1.get('fov', 70.0))),
            splines.fov_to_focal_length(float(k2.get('fov', 70.0))),
            splines.fov_to_focal_length(float(k3.get('fov', 70.0))),
            t1, t2, t3, amount,
        )
        return {'kind': 'fov', 'fov': splines.focal_length_to_fov(fl)}
    if track_type == 'CAMERA_SHAKE':
        return {
            'kind': 'camera_shake',
            'frequencyX': splines.catmull_rom_value(
                float(k0.get('frequencyX', 1.0)), float(k1.get('frequencyX', 1.0)),
                float(k2.get('frequencyX', 1.0)), float(k3.get('frequencyX', 1.0)), t1, t2, t3, amount
            ),
            'amplitudeX': splines.catmull_rom_value(
                float(k0.get('amplitudeX', 0.0)), float(k1.get('amplitudeX', 0.0)),
                float(k2.get('amplitudeX', 0.0)), float(k3.get('amplitudeX', 0.0)), t1, t2, t3, amount
            ),
            'frequencyY': splines.catmull_rom_value(
                float(k0.get('frequencyY', 1.0)), float(k1.get('frequencyY', 1.0)),
                float(k2.get('frequencyY', 1.0)), float(k3.get('frequencyY', 1.0)), t1, t2, t3, amount
            ),
            'amplitudeY': splines.catmull_rom_value(
                float(k0.get('amplitudeY', 0.0)), float(k1.get('amplitudeY', 0.0)),
                float(k2.get('amplitudeY', 0.0)), float(k3.get('amplitudeY', 0.0)), t1, t2, t3, amount
            ),
        }
    if track_type == 'SPEED':
        tr = splines.catmull_rom_value(
            float(k0.get('tickrate', 20.0)), float(k1.get('tickrate', 20.0)),
            float(k2.get('tickrate', 20.0)), float(k3.get('tickrate', 20.0)), t1, t2, t3, amount
        )
        return {'kind': 'tickrate', 'tickrate': tr}
    if track_type == 'TIME_OF_DAY':
        tv = splines.catmull_rom_value(
            float(k0.get('time', 6000)), float(k1.get('time', 6000)),
            float(k2.get('time', 6000)), float(k3.get('time', 6000)), t1, t2, t3, amount
        )
        return {'kind': 'time_of_day', 'time': int(round(tv))}
    return _interp_change(_create_change(track_type, k1), _create_change(track_type, k2), amount)


def _hermite_change(
    track_type: str,
    samples: list[tuple[float, dict[str, Any]]],
    rt_tick: float,
) -> dict[str, Any]:
    if track_type == 'CAMERA':
        return {
            'kind': 'camera_pos',
            'position': splines.hermite_position([(t, _vec3(k.get('position'))) for t, k in samples], rt_tick),
            'yaw': splines.hermite_degrees([(t, float(k.get('yaw', 0.0))) for t, k in samples], rt_tick),
            'pitch': splines.hermite_degrees([(t, float(k.get('pitch', 0.0))) for t, k in samples], rt_tick),
            'roll': splines.hermite_degrees([(t, float(k.get('roll', 0.0))) for t, k in samples], rt_tick),
        }
    if track_type == 'CAMERA_ORBIT':
        return {
            'kind': 'camera_orbit',
            'center': splines.hermite_position([(t, _vec3(k.get('center'))) for t, k in samples], rt_tick),
            'distance': splines.hermite_value([(t, float(k.get('distance', 5.0))) for t, k in samples], rt_tick),
            'yaw': splines.hermite_value([(t, float(k.get('yaw', 0.0))) for t, k in samples], rt_tick),
            'pitch': splines.hermite_value([(t, float(k.get('pitch', 0.0))) for t, k in samples], rt_tick),
        }
    if track_type == 'TRACK_ENTITY':
        nearest = min(samples, key=lambda s: abs(s[0] - rt_tick))[1]
        return {
            'kind': 'track_entity',
            'target': str(nearest.get('target', '')),
            'bodyPart': str(nearest.get('bodyPart', 'HEAD')),
            'yawOffset': splines.hermite_value([(t, float(k.get('yawOffset', 0.0))) for t, k in samples], rt_tick),
            'pitchOffset': splines.hermite_value([(t, float(k.get('pitchOffset', 0.0))) for t, k in samples], rt_tick),
            'positionOffset': splines.hermite_position([(t, _vec3(k.get('positionOffset'))) for t, k in samples], rt_tick),
            'viewOffset': splines.hermite_position([(t, _vec3(k.get('viewOffset'))) for t, k in samples], rt_tick),
            'roll': splines.hermite_degrees([(t, float(k.get('roll', 0.0))) for t, k in samples], rt_tick),
        }
    if track_type == 'FOV':
        fl = splines.hermite_value([(t, splines.fov_to_focal_length(float(k.get('fov', 70.0)))) for t, k in samples], rt_tick)
        return {'kind': 'fov', 'fov': splines.focal_length_to_fov(fl)}
    if track_type == 'CAMERA_SHAKE':
        return {
            'kind': 'camera_shake',
            'frequencyX': splines.hermite_value([(t, float(k.get('frequencyX', 1.0))) for t, k in samples], rt_tick),
            'amplitudeX': splines.hermite_value([(t, float(k.get('amplitudeX', 0.0))) for t, k in samples], rt_tick),
            'frequencyY': splines.hermite_value([(t, float(k.get('frequencyY', 1.0))) for t, k in samples], rt_tick),
            'amplitudeY': splines.hermite_value([(t, float(k.get('amplitudeY', 0.0))) for t, k in samples], rt_tick),
        }
    if track_type == 'SPEED':
        return {'kind': 'tickrate', 'tickrate': splines.hermite_value([(t, float(k.get('tickrate', 20.0))) for t, k in samples], rt_tick)}
    if track_type == 'TIME_OF_DAY':
        return {'kind': 'time_of_day', 'time': int(round(splines.hermite_value([(t, float(k.get('time', 6000))) for t, k in samples], rt_tick)))}
    return _create_change(track_type, samples[0][1])


def _evaluate_track(
    track_type: str,
    ticks: list[int],
    kfs: list[dict[str, Any]],
    query_tick: float,
    rt_map: splines.RealTimeMapping | None,
) -> dict[str, Any] | None:
    if not ticks:
        return None

    if track_type == 'TIMELAPSE':
        lo_idx = bisect_right(ticks, int(math.floor(query_tick))) - 1
        hi_idx = lo_idx + 1
        if 0 <= lo_idx and hi_idx < len(ticks):
            lo_out = int(kfs[lo_idx].get('ticks', 0))
            hi_out = int(kfs[hi_idx].get('ticks', 0))
            if hi_out > lo_out:
                tr = float(ticks[hi_idx] - ticks[lo_idx]) / float(hi_out - lo_out) * 20.0
                return {'kind': 'tickrate', 'tickrate': tr}
        return None

    lo_idx = bisect_right(ticks, int(math.floor(query_tick))) - 1
    if lo_idx < 0:
        return None

    lo_tick = ticks[lo_idx]
    lo_kf = kfs[lo_idx]
    if query_tick == float(lo_tick):
        return _create_change(track_type, lo_kf)

    left_interp = _kf_sides(lo_kf)[1]  # rightSide of lower keyframe
    if left_interp == 'HOLD':
        return _create_change(track_type, lo_kf)

    hi_idx = lo_idx + 1
    if hi_idx >= len(ticks):
        if int(query_tick) == lo_tick:
            return _create_change(track_type, lo_kf)
        return None

    hi_tick = ticks[hi_idx]
    hi_kf = kfs[hi_idx]
    right_interp = _kf_sides(hi_kf)[0]  # leftSide of upper keyframe
    if right_interp == 'HOLD':
        right_interp = left_interp

    rt_tick = query_tick if rt_map is None else rt_map.get_real_time(query_tick)
    rt_lo = float(lo_tick) if rt_map is None else rt_map.get_real_time(float(lo_tick))
    rt_hi = float(hi_tick) if rt_map is None else rt_map.get_real_time(float(hi_tick))

    denom = rt_hi - rt_lo
    amount = 0.0 if abs(denom) < 1e-9 else (rt_tick - rt_lo) / denom

    left_change: dict[str, Any] | None = None
    right_change: dict[str, Any] | None = None

    if left_interp == 'SMOOTH' or right_interp == 'SMOOTH':
        before_idx = lo_idx - 1
        if before_idx < 0 or _kf_interp(kfs[before_idx]) == 'HOLD':
            before_idx = lo_idx
        after_idx = hi_idx + 1
        if after_idx >= len(ticks) or _kf_interp(hi_kf) == 'HOLD':
            after_idx = hi_idx

        rt_before = float(ticks[before_idx]) if rt_map is None else rt_map.get_real_time(float(ticks[before_idx]))
        rt_after = float(ticks[after_idx]) if rt_map is None else rt_map.get_real_time(float(ticks[after_idx]))

        smooth_ch = _smooth_change(
            track_type, kfs[before_idx], lo_kf, hi_kf, kfs[after_idx],
            rt_before, rt_lo, rt_hi, rt_after, amount
        )
        if left_interp == 'SMOOTH':
            left_change = smooth_ch
        if right_interp == 'SMOOTH':
            right_change = smooth_ch

    if left_interp == 'HERMITE' or right_interp == 'HERMITE':
        seg_lo = lo_idx
        while seg_lo > 0:
            if _kf_interp(kfs[seg_lo - 1]) == 'HOLD':
                break
            seg_lo -= 1
        seg_hi = hi_idx
        while seg_hi + 1 < len(ticks):
            seg_hi += 1
            if _kf_interp(kfs[seg_hi]) == 'HOLD':
                break
        seg_samples = [
            (float(ticks[i]) if rt_map is None else rt_map.get_real_time(float(ticks[i])), kfs[i])
            for i in range(seg_lo, seg_hi + 1)
        ]
        hermite_ch = _hermite_change(track_type, seg_samples, rt_tick)
        if left_interp == 'HERMITE':
            left_change = hermite_ch
        if right_interp == 'HERMITE':
            right_change = hermite_ch

    if left_change is None or right_change is None:
        adjusted = splines.sided_interpolate(left_interp, right_interp, amount)
        base_ch = _create_change(track_type, lo_kf)
        if adjusted != 0.0:
            base_ch = _interp_change(base_ch, _create_change(track_type, hi_kf), adjusted)
        if left_change is None:
            left_change = base_ch
        if right_change is None:
            right_change = base_ch

    return _interp_change(left_change, right_change, amount)


class _CompiledScene:
    def __init__(self, scene_json: dict[str, Any], use_realtime_interp: bool = True) -> None:
        self.name: str = str(scene_json.get('name') or 'Scene 1')
        self.export_start_ticks: int = int(scene_json.get('exportStartTicks', -1))
        self.export_end_ticks: int = int(scene_json.get('exportEndTicks', -1))
        self.tracks: list[tuple[str, list[int], list[dict[str, Any]]]] = []

        for tr in scene_json.get('keyframeTracks') or []:
            if not tr.get('enabled', True):
                continue
            t_type = str(tr.get('keyframeType') or '')
            if t_type not in _TRACK_CHANGE_GROUP:
                continue
            ticks, kfs = _sorted_track_keyframes(tr)
            if ticks:
                self.tracks.append((t_type, ticks, kfs))

        self.rt_map: splines.RealTimeMapping | None = (
            self._build_realtime_mapping() if use_realtime_interp else None
        )

    def _build_realtime_mapping(self) -> splines.RealTimeMapping:
        rt_map = splines.RealTimeMapping()
        speed_tracks = [(tt, ts, kfs) for tt, ts, kfs in self.tracks if _TRACK_CHANGE_GROUP[tt] == 'tickrate']
        if not speed_tracks:
            return rt_map

        start = min(ts[0] for _, ts, _ in speed_tracks)
        end = max(ts[-1] for _, ts, _ in speed_tracks)
        last_applicable = max((ts[-1] for tt, ts, _ in speed_tracks if tt != 'TIMELAPSE'), default=-1)

        last_speed = float('nan')
        for tick in range(start, end + 1):
            for tt, ts, kfs in speed_tracks:
                ch = _evaluate_track(tt, ts, kfs, float(tick), rt_map)
                if ch is not None and ch['kind'] == 'tickrate':
                    spd = max(MIN_TICKRATE, float(ch['tickrate'])) / 20.0
                    if spd != last_speed:
                        last_speed = spd
                        rt_map.add_mapping(tick, spd)
                    break

        for tt, ts, kfs in speed_tracks:
            ch = _evaluate_track(tt, ts, kfs, float(end + 1), rt_map)
            if ch is not None and ch['kind'] == 'tickrate':
                spd = max(MIN_TICKRATE, float(ch['tickrate'])) / 20.0
                if spd != last_speed:
                    rt_map.add_mapping(end + 1, spd)
                return rt_map

        for tt, ts, kfs in speed_tracks:
            if tt != 'TIMELAPSE' and ts[-1] == last_applicable:
                ch = _evaluate_track(tt, ts, kfs, float(last_applicable), rt_map)
                if ch is not None and ch['kind'] == 'tickrate':
                    spd = max(MIN_TICKRATE, float(ch['tickrate'])) / 20.0
                    if spd != last_speed:
                        rt_map.add_mapping(end + 1, spd)
                    return rt_map

        rt_map.add_mapping(end + 1, 1.0)
        return rt_map

    def tick_bounds(self, total_replay_ticks: int) -> tuple[int, int]:
        if self.export_start_ticks >= 0 or self.export_end_ticks >= 0:
            s = max(0, self.export_start_ticks)
            e = self.export_end_ticks if self.export_end_ticks >= 0 else max(s + 1, total_replay_ticks)
            return s, max(s + 1, e)
        all_min = [ts[0] for _, ts, _ in self.tracks if ts]
        all_max = [ts[-1] for _, ts, _ in self.tracks if ts]
        if all_min and all_max:
            s = min(all_min)
            e = max(all_max)
            return s, max(s + 1, e)
        return 0, max(1, total_replay_ticks)

    def apply_at(self, tick: float, allowed_groups: set[str], always_apply_last: bool) -> dict[str, dict[str, Any]]:
        applied: dict[str, dict[str, Any]] = {}
        fallback: dict[str, tuple[str, list[int], list[dict[str, Any]]]] = {}

        for tt, ts, kfs in self.tracks:
            group = _TRACK_CHANGE_GROUP[tt]
            if group not in allowed_groups or group in applied:
                continue

            ch = _evaluate_track(tt, ts, kfs, tick, self.rt_map)
            if ch is None:
                if always_apply_last and tt != 'TIMELAPSE' and ts[-1] <= tick:
                    prev = fallback.get(group)
                    if prev is None or ts[-1] > prev[1][-1]:
                        fallback[group] = (tt, ts, kfs)
                continue

            applied[group] = ch
            fallback.pop(group, None)

        if always_apply_last:
            for group, (tt, ts, kfs) in fallback.items():
                ch = _evaluate_track(tt, ts, kfs, float(ts[-1]), self.rt_map)
                if ch is not None:
                    applied[group] = ch

        return applied


def _calculate_schedule(
    scene: _CompiledScene,
    start_tick: int,
    end_tick: int,
    fps: float,
    respect_speed_and_freeze: bool,
) -> list[tuple[float, float, bool]]:
    """Exact port of `ExportJob.calculateTicks` using 34-digit Decimal precision (`DECIMAL128`)."""
    count = max(1, end_tick - start_tick)
    safe_fps = max(1.0, float(fps))

    if not respect_speed_and_freeze:
        step = 20.0 / safe_fps
        n_frames = max(1, int(math.floor(count * safe_fps / 20.0)))
        return [(min(float(count), i * step), min(float(count), i * step), False) for i in range(n_frames + 1)]

    frames: list[tuple[float, float, bool]] = [(0.0, 0.0, False)]
    with localcontext() as ctx:
        ctx.prec = 34
        last_residual = Decimal(0)
        residual = Decimal(0)
        fps_recip = Decimal(1) / Decimal(str(safe_fps))
        current_tick = 0
        start_frozen = -1

        while current_tick <= count:
            remaining = Decimal(1)
            tickrate = 20.0
            frozen = False
            frozen_delay = 0

            while remaining > 0:
                res = scene.apply_at(
                    float(start_tick + current_tick) + float(residual),
                    {'tickrate', 'freeze'},
                    always_apply_last=True,
                )
                tickrate = max(MIN_TICKRATE, float(res['tickrate']['tickrate'])) if 'tickrate' in res else 20.0
                if 'freeze' in res:
                    frozen = bool(res['freeze']['freeze'])
                    frozen_delay = int(res['freeze']['freezeDelay'])
                else:
                    frozen = False
                    frozen_delay = 0

                ticks_this_frame = Decimal(str(tickrate)) * fps_recip * remaining
                if ticks_this_frame > 1:
                    residual += Decimal(1)
                    last_rem = remaining
                    remaining = remaining * (Decimal(1) - (Decimal(1) / ticks_this_frame))
                    if remaining >= last_rem:
                        break
                else:
                    residual += ticks_this_frame
                    break

            rounded = int(residual)
            residual -= Decimal(rounded)
            current_tick += rounded
            if current_tick >= count:
                break

            cur_double = float(current_tick) + float(residual)
            if rounded > 0 and cur_double % 1.0 == 0.0:
                residual = Decimal(0)

            if rounded < 0 or (rounded == 0 and residual <= last_residual):
                current_tick += 1
                residual = Decimal(0)
                cur_double = float(current_tick)
            last_residual = residual

            if not frozen:
                start_frozen = -1
                frames.append((cur_double, cur_double, False))
            else:
                if start_frozen < 0:
                    start_frozen = current_tick
                if frozen_delay <= 0:
                    frames.append((cur_double, min(cur_double, float(start_frozen)), True))
                    continue

                delta = cur_double - start_frozen
                freeze_ct = 0.999 if frozen_delay <= 5 else 1.999
                freeze_deriv = 1.0 if frozen_delay <= 5 else 0.5
                if delta > frozen_delay:
                    frames.append((cur_double, min(cur_double, start_frozen + freeze_ct), True))
                elif frozen_delay == 1:
                    frames.append((cur_double, min(cur_double, start_frozen + freeze_ct), False))
                else:
                    base = splines.get_freeze_power_base(frozen_delay, freeze_deriv)
                    ct = freeze_ct * splines.calculate_freeze_client_tick(delta, frozen_delay, base)
                    frames.append((cur_double, min(cur_double, start_frozen + ct), False))

    return frames


def _sample_entity_pose(samples: list[EntityPoseSample], query_tick: float) -> EntityPoseSample | None:
    if not samples:
        return None
    ticks = [s.tick for s in samples]
    idx = bisect_right(ticks, int(math.floor(query_tick))) - 1
    if idx < 0:
        return samples[0]
    if idx + 1 >= len(samples):
        return samples[-1]
    a = samples[idx]
    b = samples[idx + 1]
    dt = b.tick - a.tick
    if dt <= 0:
        return a
    t = max(0.0, min(1.0, (query_tick - a.tick) / float(dt)))
    return EntityPoseSample(
        tick=a.tick,
        x=splines.lerp(a.x, b.x, t),
        y=splines.lerp(a.y, b.y, t),
        z=splines.lerp(a.z, b.z, t),
        yaw=splines.lerp_angle(a.yaw, b.yaw, t),
        pitch=splines.lerp_angle(a.pitch, b.pitch, t),
        head_y_rot=splines.lerp_angle(a.head_y_rot, b.head_y_rot, t),
        on_ground=a.on_ground,
    )


def evaluate_flashback_scene(
    editor_state: dict[str, Any] | None,
    recording: FlashbackRecording | None = None,
    scene_index: int | None = None,
    fps: float = 60.0,
    eye_height: float = 1.62,
    origin: tuple[float, float, float] = (0.0, 0.0, 0.0),
    respect_speed_and_freeze: bool = True,
    use_realtime_interp: bool = True,
    default_fov: float = 70.0,
) -> dict[str, Any]:
    """Evaluate a Flashback EditorState scene + optional `.zip` recording into `.replay` v2.3 `camera.json`."""
    visuals = (editor_state or {}).get('replayVisuals') or {}
    scenes = (editor_state or {}).get('scenes') or []
    if scene_index is None:
        scene_index = int((editor_state or {}).get('sceneIndex', 0))
    scene_json = scenes[scene_index] if 0 <= scene_index < len(scenes) else {'name': 'Scene 1', 'keyframeTracks': []}

    compiled = _CompiledScene(scene_json, use_realtime_interp=use_realtime_interp)
    total_ticks = recording.total_ticks if recording else 200
    start_tick, end_tick = compiled.tick_bounds(total_ticks)

    schedule = _calculate_schedule(compiled, start_tick, end_tick, fps, respect_speed_and_freeze)

    # Resolution from ReplayVisuals aspect ratio
    res_w, res_h = 1920, 1080
    if visuals.get('sizing') == 'CHANGE_ASPECT_RATIO':
        ar = str(visuals.get('changeAspectRatio') or 'ASPECT_16_9')
        res_w, res_h = ASPECT_RESOLUTIONS.get(ar, (1920, 1080))

    # Build lookup for TRACK_ENTITY fallback (map first local player UUID -> largest entity track if available)
    entity_lookup: dict[str, list[EntityPoseSample]] = {}
    if recording and recording.entity_tracks:
        # Pick primary dimension with most entity samples
        primary_dim = max(recording.entity_tracks.items(), key=lambda kv: sum(len(v) for v in kv[1].values()))[1]
        if recording.local_players and primary_dim:
            # Match local player to closest initial position track
            lp = recording.local_players[0]
            best_id = min(
                primary_dim.keys(),
                key=lambda eid: (
                    (primary_dim[eid][0].x - lp.initial_pos[0]) ** 2
                    + (primary_dim[eid][0].y - lp.initial_pos[1]) ** 2
                    + (primary_dim[eid][0].z - lp.initial_pos[2]) ** 2
                ),
            )
            entity_lookup[lp.uuid] = primary_dim[best_id]

    # Visual state trackers (mirrors ReplayVisuals + CameraRotation)
    cur_pos: splines.Vec3 = (0.0, 0.0, 0.0)
    cur_yaw = 0.0
    cur_pitch = 0.0
    cur_roll = float(visuals.get('overrideRollAmount', 0.0)) if visuals.get('overrideRoll') else 0.0
    cur_fov = float(visuals.get('overrideFovAmount', default_fov)) if visuals.get('overrideFov') and float(visuals.get('overrideFovAmount', -1.0)) > 0 else default_fov
    cur_tod = int(visuals.get('overrideTimeOfDay', 6000))
    if cur_tod < 0:
        cur_tod = 6000

    weather_mode = str(visuals.get('overrideWeatherMode', 'NONE'))
    rain_level = 1.0 if weather_mode in ('OVERCAST', 'RAINING', 'SNOWING', 'THUNDERING') else 0.0
    thunder_level = 1.0 if weather_mode == 'THUNDERING' else 0.0

    shake_enabled = bool(visuals.get('overrideCameraShake', False))
    shake_fx = float(visuals.get('cameraShakeXFrequency', 1.0))
    shake_ax = float(visuals.get('cameraShakeXAmplitude', 0.0))
    shake_fy = float(visuals.get('cameraShakeYFrequency', 1.0))
    shake_ay = float(visuals.get('cameraShakeYAmplitude', 0.0))

    noise = FastNoiseLite2D(seed=1337, frequency=0.01)
    shake_time_x = 0.0
    shake_time_y = 0.0
    last_shake_tick = 0.0

    ox, oy, oz = float(origin[0]), float(origin[1]), float(origin[2])
    out_frames: list[dict[str, Any]] = []

    allowed_visual = {'camera_pos', 'camera_orbit', 'track_entity', 'fov', 'camera_shake', 'time_of_day'}

    for frame_idx, (server_tick, client_tick, frozen) in enumerate(schedule):
        abs_tick = float(start_tick) + server_tick
        changes = compiled.apply_at(abs_tick, allowed_visual, always_apply_last=False)

        # Camera position/rotation tracks
        if 'camera_pos' in changes:
            ch = changes['camera_pos']
            px, py, pz = ch['position']
            cur_pos = (px, py + eye_height, pz)
            cur_yaw = float(ch['yaw'])
            cur_pitch = float(ch['pitch'])
            cur_roll = float(ch['roll'])

        if 'camera_orbit' in changes:
            ch = changes['camera_orbit']
            cx, cy, cz = ch['center']
            dist = float(ch['distance'])
            yaw = float(ch['yaw'])
            pitch = float(ch['pitch'])
            yr = math.radians(-yaw)
            pr = math.radians(pitch)
            lx = math.sin(yr) * math.cos(pr)
            ly = -math.sin(pr)
            lz = math.cos(yr) * math.cos(pr)
            # Orbit center is already in eye space (MC subtracts eyeHeight before snapTo, then Camera adds it back)
            cur_pos = (cx - lx * dist, cy - ly * dist, cz - lz * dist)
            cur_yaw = yaw
            cur_pitch = pitch
            cur_roll = 0.0

        if 'track_entity' in changes:
            ch = changes['track_entity']
            samples = entity_lookup.get(ch['target'])
            if samples:
                pose = _sample_entity_pose(samples, float(start_tick) + client_tick)
                if pose is not None:
                    bp = ch['bodyPart']
                    if bp == 'HEAD':
                        limb = (pose.x, pose.y + eye_height, pose.z)
                        eyaw, epitch = pose.head_y_rot, pose.pitch
                    elif bp == 'BODY':
                        limb = (pose.x, pose.y + 0.9, pose.z)
                        eyaw, epitch = pose.yaw, 0.0
                    else:
                        limb = (pose.x, pose.y, pose.z)
                        eyaw, epitch = 0.0, 0.0

                    yaw_off = float(ch['yawOffset'])
                    pitch_off = float(ch['pitchOffset'])
                    epitch = epitch * math.cos(math.radians(yaw_off)) + pitch_off
                    eyaw = eyaw + yaw_off

                    vo = Vector(ch['viewOffset'])
                    vo.rotate(Quaternion((1.0, 0.0, 0.0), math.radians(-epitch)))
                    vo.rotate(Quaternion((0.0, 1.0, 0.0), math.radians(180.0 - eyaw)))
                    po = ch['positionOffset']
                    cur_pos = (limb[0] + po[0] + vo.x, limb[1] + po[1] + vo.y, limb[2] + po[2] + vo.z)
                    cur_yaw = eyaw
                    cur_pitch = epitch
                    cur_roll = float(ch['roll'])

        if 'fov' in changes:
            cur_fov = float(changes['fov']['fov'])

        if 'time_of_day' in changes:
            cur_tod = int(changes['time_of_day']['time'])

        if 'camera_shake' in changes:
            ch = changes['camera_shake']
            shake_enabled = True
            shake_fx = float(ch['frequencyX'])
            shake_ax = float(ch['amplitudeX'])
            shake_fy = float(ch['frequencyY'])
            shake_ay = float(ch['amplitudeY'])

        # Build MC Camera.rotation() quaternion: rotationYXZ(PI - yaw, -pitch, 0) * rotateZ(roll)
        q_y = Quaternion((0.0, 1.0, 0.0), math.pi - math.radians(cur_yaw))
        q_x = Quaternion((1.0, 0.0, 0.0), -math.radians(cur_pitch))
        q_mc = q_y @ q_x

        if abs(cur_roll) >= 0.01:
            q_mc = q_mc @ Quaternion((0.0, 0.0, 1.0), math.radians(cur_roll))

        if shake_enabled and (shake_ax != 0.0 or shake_ay != 0.0):
            # Evaluate current tickrate for speedFactor = 20 / desiredTickRate
            tr_res = compiled.apply_at(abs_tick, {'tickrate'}, always_apply_last=True)
            desired_tr = max(MIN_TICKRATE, float(tr_res['tickrate']['tickrate'])) if 'tickrate' in tr_res else 20.0
            speed_factor = 20.0 / desired_tr

            if server_tick < last_shake_tick:
                last_shake_tick = server_tick
                shake_time_x = 0.0
                shake_time_y = 0.0
            elif server_tick > last_shake_tick:
                dt = server_tick - last_shake_tick
                shake_time_y += dt * speed_factor * shake_fy * 2.0
                shake_time_x += dt * speed_factor * shake_fx * 2.0
                last_shake_tick = server_tick

            y_rot = noise.get_noise(shake_time_x, -10000.0) * 2.0 * math.pi
            x_rot = noise.get_noise(-10000.0, shake_time_y) * 2.0 * math.pi
            q_shake_y = Quaternion((0.0, 1.0, 0.0), y_rot * shake_ax / 360.0)
            q_shake_x = Quaternion((1.0, 0.0, 0.0), x_rot * shake_ay / 360.0)
            q_mc = q_mc @ q_shake_y @ q_shake_x

        q_mc.normalize()

        out_frames.append({
            'frame': frame_idx,
            'serverTick': server_tick,
            'clientTick': client_tick,
            'frozen': frozen,
            'pos': [cur_pos[0] - ox, cur_pos[1] - oy, cur_pos[2] - oz],
            'rot': [q_mc.w, q_mc.x, q_mc.y, q_mc.z],
            'fov': cur_fov,
            'timeOfDay': cur_tod,
            'rainLevel': rain_level,
            'thunderLevel': thunder_level,
        })

    # Convert markers from metadata.json
    out_markers: list[dict[str, Any]] = []
    if recording and recording.markers:
        for tick, m in sorted(recording.markers.items()):
            if tick < start_tick or tick > end_tick:
                continue
            rel = tick - start_tick
            mapped_frame = _find_frame_for_server_tick(schedule, rel, fps)
            pos_block = m.get('position')
            m_pos = None
            if isinstance(pos_block, dict) and isinstance(pos_block.get('position'), list):
                p = pos_block['position']
                m_pos = [float(p[0]) - ox, float(p[1]) - oy, float(p[2]) - oz]
            rgb = int(m.get('colour', 0xFFFFFF))
            out_markers.append({
                'tick': tick,
                'frame': mapped_frame,
                'name': str(m.get('description') or f'Marker @{tick}'),
                'position': m_pos,
                'color': [((rgb >> 16) & 0xFF) / 255.0, ((rgb >> 8) & 0xFF) / 255.0, (rgb & 0xFF) / 255.0],
            })

    return {
        'source': 'flashback_direct',
        'fps': float(fps),
        'resolution': [res_w, res_h],
        'startTick': start_tick,
        'endTick': end_tick,
        'tickStride': 1,
        'replayUuid': recording.uuid if recording else None,
        'replayName': recording.name if recording else compiled.name,
        'sceneName': compiled.name,
        'origin': [int(round(ox)), int(round(oy)), int(round(oz))],
        'frames': out_frames,
        'markers': out_markers,
    }


def _find_frame_for_server_tick(
    schedule: list[tuple[float, float, bool]],
    rel_tick: float,
    fps: float,
) -> float:
    if not schedule:
        return rel_tick * fps / 20.0
    for i, (st, _ct, _fr) in enumerate(schedule):
        if st >= rel_tick:
            if i == 0:
                return 0.0
            prev = schedule[i - 1][0]
            denom = st - prev
            return (i - 1) + (rel_tick - prev) / denom if denom > 1e-9 else float(i)
    return float(len(schedule) - 1)
