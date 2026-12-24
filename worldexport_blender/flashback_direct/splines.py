"""Exact Python port of Flashback's spline, easing, FOV, real-time warping, and freeze math."""

from bisect import bisect_right
import math
from typing import Sequence


Vec3 = tuple[float, float, float]


def wrap_degrees(angle: float) -> float:
    """Match Minecraft's `Mth.wrapDegrees(float)` wrapping into `[-180, 180)`."""
    a = angle % 360.0
    if a >= 180.0:
        a -= 360.0
    if a < -180.0:
        a += 360.0
    return a


def lerp(a: float, b: float, t: float) -> float:
    return a + (b - a) * t


def lerp_angle(a: float, b: float, t: float) -> float:
    return a + wrap_degrees(b - a) * t


def lerp_vec3(a: Vec3, b: Vec3, t: float) -> Vec3:
    return (
        a[0] + (b[0] - a[0]) * t,
        a[1] + (b[1] - a[1]) * t,
        a[2] + (b[2] - a[2]) * t,
    )


def fov_to_focal_length(fov: float) -> float:
    return 1.0 / math.tan(math.radians(fov) * 0.5)


def focal_length_to_fov(focal_length: float) -> float:
    return math.degrees(math.atan(1.0 / focal_length) * 2.0)


# --- Sided interpolation types (matching InterpolationType / SidedInterpolationType) ---

INTERP_SIDES: dict[str, tuple[str, str]] = {
    'SMOOTH': ('SMOOTH', 'SMOOTH'),
    'LINEAR': ('LINEAR', 'LINEAR'),
    'EASE_IN': ('EASE', 'LINEAR'),
    'EASE_OUT': ('LINEAR', 'EASE'),
    'EASE_IN_OUT': ('EASE', 'EASE'),
    'HOLD': ('HOLD', 'HOLD'),
    'HERMITE': ('HERMITE', 'HERMITE'),
}


def sided_interpolate(left: str, right: str, amount: float) -> float:
    """Exact port of `SidedInterpolationType.interpolate(left, right, amount)`."""
    left_special = left in ('SMOOTH', 'HERMITE')
    right_special = right in ('SMOOTH', 'HERMITE')

    if left_special:
        if right_special:
            left = 'LINEAR'
            right = 'LINEAR'
        else:
            left = right
    elif right_special:
        right = left

    if left == 'HOLD':
        return 0.0
    if right == 'HOLD':
        right = left

    if left == 'LINEAR':
        if right == 'LINEAR':
            return amount
        if right == 'EASE':
            return 1.0 - (1.0 - amount) ** 3
    elif left == 'EASE':
        if right == 'LINEAR':
            return amount ** 3
        if right == 'EASE':
            if amount < 0.5:
                return 4.0 * amount * amount * amount
            return 1.0 - ((-2.0 * amount + 2.0) ** 3) / 2.0

    return amount


# --- Centripetal time-clamped Catmull-Rom (matching CatmullRom.java) ---

def _catmull_knots(
    tj1: float, tj2: float, tj3: float, time1: float, time2: float, time3: float
) -> tuple[float, float, float, float] | None:
    avg_tj = (tj1 + tj2 + tj3) / 3.0
    if avg_tj == 0.0:
        return None
    avg_time = time3 / 3.0
    relation = avg_time / avg_tj

    def clamped_dt(tj: float, raw_dt: float) -> float:
        if raw_dt <= 0.0:
            return 0.0
        factor = (tj * relation) / raw_dt
        factor = max(0.4, min(2.5, factor))
        return (tj * relation) / factor

    dt1 = clamped_dt(tj1, time1)
    dt2 = clamped_dt(tj2, time2 - time1)
    dt3 = clamped_dt(tj3, time3 - time2)

    t0 = 0.0
    t1 = t0 + dt1
    t2 = t1 + dt2
    t3 = t2 + dt3
    return (t0, t1, t2, t3)


def catmull_rom_position(
    p0: Vec3, p1: Vec3, p2: Vec3, p3: Vec3,
    time1: float, time2: float, time3: float, amount: float
) -> Vec3:
    def dist_pow(a: Vec3, b: Vec3) -> float:
        dx = b[0] - a[0]
        dy = b[1] - a[1]
        dz = b[2] - a[2]
        return (dx * dx + dy * dy + dz * dz) ** 0.25

    knots = _catmull_knots(dist_pow(p0, p1), dist_pow(p1, p2), dist_pow(p2, p3), time1, time2, time3)
    if knots is None:
        return p1
    t0, t1, t2, t3 = knots
    t = t1 + (t2 - t1) * amount

    a1 = lerp_vec3(p0, p1, 0.5 if t0 == t1 else (t - t0) / (t1 - t0))
    a2 = lerp_vec3(p1, p2, 0.5 if t1 == t2 else (t - t1) / (t2 - t1))
    a3 = lerp_vec3(p2, p3, 0.5 if t2 == t3 else (t - t2) / (t3 - t2))

    b1 = lerp_vec3(a1, a2, 0.5 if t0 == t2 else (t - t0) / (t2 - t0))
    b2 = lerp_vec3(a2, a3, 0.5 if t1 == t3 else (t - t1) / (t3 - t1))

    return lerp_vec3(b1, b2, 0.5 if t1 == t2 else (t - t1) / (t2 - t1))


def catmull_rom_value(
    p0: float, p1: float, p2: float, p3: float,
    time1: float, time2: float, time3: float, amount: float
) -> float:
    tj1 = math.sqrt(abs(p1 - p0))
    tj2 = math.sqrt(abs(p2 - p1))
    tj3 = math.sqrt(abs(p3 - p2))
    knots = _catmull_knots(tj1, tj2, tj3, time1, time2, time3)
    if knots is None:
        return p1
    t0, t1, t2, t3 = knots
    t = t1 + (t2 - t1) * amount

    a1 = lerp(p0, p1, 0.5 if t0 == t1 else (t - t0) / (t1 - t0))
    a2 = lerp(p1, p2, 0.5 if t1 == t2 else (t - t1) / (t2 - t1))
    a3 = lerp(p2, p3, 0.5 if t2 == t3 else (t - t2) / (t3 - t2))

    b1 = lerp(a1, a2, 0.5 if t0 == t2 else (t - t0) / (t2 - t0))
    b2 = lerp(a2, a3, 0.5 if t1 == t3 else (t - t1) / (t3 - t1))

    return lerp(b1, b2, 0.5 if t1 == t2 else (t - t1) / (t2 - t1))


def catmull_rom_degrees(
    p0: float, p1: float, p2: float, p3: float,
    time1: float, time2: float, time3: float, amount: float
) -> float:
    d1 = wrap_degrees(p1 - p0)
    d2 = wrap_degrees(p2 - p1)
    d3 = wrap_degrees(p3 - p2)
    p0 = wrap_degrees(p0)
    p1 = p0 + d1
    p2 = p1 + d2
    p3 = p2 + d3

    tj1 = math.sqrt(abs(wrap_degrees(p0 - p1)))
    tj2 = math.sqrt(abs(wrap_degrees(p1 - p2)))
    tj3 = math.sqrt(abs(wrap_degrees(p2 - p3)))
    knots = _catmull_knots(tj1, tj2, tj3, time1, time2, time3)
    if knots is None:
        return p1
    t0, t1, t2, t3 = knots
    t = t1 + (t2 - t1) * amount

    a1 = lerp(p0, p1, 0.5 if t0 == t1 else (t - t0) / (t1 - t0))
    a2 = lerp(p1, p2, 0.5 if t1 == t2 else (t - t1) / (t2 - t1))
    a3 = lerp(p2, p3, 0.5 if t2 == t3 else (t - t2) / (t3 - t2))

    b1 = lerp(a1, a2, 0.5 if t0 == t2 else (t - t0) / (t2 - t0))
    b2 = lerp(a2, a3, 0.5 if t1 == t3 else (t - t1) / (t3 - t1))

    return lerp(b1, b2, amount)


# --- Hermite (value-only Newton divided-difference polynomial matching Apache commons-math3) ---

def _newton_divided_diff_eval(xs: Sequence[float], ys: Sequence[float], x: float) -> float:
    """Exact match to `org.apache.commons.math3.analysis.interpolation.HermiteInterpolator`
    when only value samples (no derivatives) are added.
    """
    n = len(xs)
    if n == 0:
        return 0.0
    if n == 1:
        return float(ys[0])

    top_diag = [float(ys[0])]
    bottom_diag = [float(ys[0])]
    abscissae = [float(xs[0])]

    for i in range(1, n):
        xi = float(xs[i])
        yi = float(ys[i])
        new_bottom = [yi]
        for j in range(1, i + 1):
            denom = xi - abscissae[i - j]
            if abs(denom) < 1e-12:
                val = new_bottom[j - 1]
            else:
                val = (new_bottom[j - 1] - bottom_diag[j - 1]) / denom
            new_bottom.append(val)
        bottom_diag = new_bottom
        top_diag.append(bottom_diag[-1])
        abscissae.append(xi)

    # Evaluate Newton form
    result = 0.0
    product = 1.0
    for i in range(n):
        result += top_diag[i] * product
        product *= (x - abscissae[i])
    return result


def hermite_value(samples: Sequence[tuple[float, float]], x: float) -> float:
    return _newton_divided_diff_eval([s[0] for s in samples], [s[1] for s in samples], x)


def hermite_position(samples: Sequence[tuple[float, Vec3]], x: float) -> Vec3:
    xs = [s[0] for s in samples]
    return (
        _newton_divided_diff_eval(xs, [s[1][0] for s in samples], x),
        _newton_divided_diff_eval(xs, [s[1][1] for s in samples], x),
        _newton_divided_diff_eval(xs, [s[1][2] for s in samples], x),
    )


def hermite_degrees(samples: Sequence[tuple[float, float]], x: float) -> float:
    xs: list[float] = []
    unwrapped: list[float] = []
    last_angle = 0.0
    for t, deg in samples:
        angle = last_angle + wrap_degrees(deg - last_angle)
        xs.append(t)
        unwrapped.append(angle)
        last_angle = angle
    return wrap_degrees(_newton_divided_diff_eval(xs, unwrapped, x))


# --- RealTimeMapping (matching RealTimeMapping.java) ---

class RealTimeMapping:
    def __init__(self) -> None:
        self._ticks: list[int] = []
        self._speeds: list[float] = []
        self._rt_until: list[float] = []

    def add_mapping(self, tick: int, speed: float) -> None:
        rt_until = self.get_real_time(float(tick))
        self._ticks.append(int(tick))
        self._speeds.append(max(1e-6, float(speed)))
        self._rt_until.append(rt_until)

    def get_real_time(self, tick: float) -> float:
        if tick <= 0.0 or not self._ticks:
            return tick
        idx = bisect_right(self._ticks, int(tick)) - 1
        if idx < 0:
            return tick
        return self._rt_until[idx] + (tick - self._ticks[idx]) / self._speeds[idx]


# --- FreezeSlowdownFormula (matching FreezeSlowdownFormula.java) ---

_freeze_power_cache: dict[tuple[int, float], float] = {}


def _compute_deriv_at_zero(freeze_ticks: int, base: float) -> float:
    b4 = base ** 4
    return -4.0 * math.log(base) / (freeze_ticks - freeze_ticks * b4)


def get_freeze_power_base(freeze_ticks: int, target_derivative: float) -> float:
    ft = max(1, min(10, int(freeze_ticks)))
    key = (ft, target_derivative)
    if key in _freeze_power_cache:
        return _freeze_power_cache[key]

    lo = 0.05
    hi = 0.95
    if _compute_deriv_at_zero(ft, lo) < target_derivative:
        _freeze_power_cache[key] = lo
        return lo
    if _compute_deriv_at_zero(ft, hi) > target_derivative:
        _freeze_power_cache[key] = hi
        return hi

    mid = (lo + hi) * 0.5
    for _ in range(100):
        if _compute_deriv_at_zero(ft, mid) > target_derivative:
            lo = mid
        else:
            hi = mid
        mid = (lo + hi) * 0.5

    _freeze_power_cache[key] = mid
    return mid


def calculate_freeze_client_tick(server_ticks: float, frozen_delay: int, freeze_power_base: float) -> float:
    return (1.0 - (freeze_power_base ** (4.0 * server_ticks / frozen_delay))) / (1.0 - (freeze_power_base ** 4))
