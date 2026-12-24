"""Exact bit-accurate Python port of FastNoiseLite OpenSimplex2 2D noise (MIT License, Jordan Peck),
matching Flashback's `CameraRotation` procedural camera shake (seed=1337, frequency=0.01).
"""

import math

_PRIME_X = 501125321
_PRIME_Y = 1136930381
_SQRT3 = 1.7320508075688772
_F2 = 0.5 * (_SQRT3 - 1.0)
_G2 = (3.0 - _SQRT3) / 6.0

_GRADIENTS_2D = (
    0.130526192220052, 0.99144486137381, 0.38268343236509, 0.923879532511287,
    0.608761429008721, 0.793353340291235, 0.793353340291235, 0.608761429008721,
    0.923879532511287, 0.38268343236509, 0.99144486137381, 0.130526192220051,
    0.99144486137381, -0.130526192220051, 0.923879532511287, -0.38268343236509,
    0.793353340291235, -0.60876142900872, 0.608761429008721, -0.793353340291235,
    0.38268343236509, -0.923879532511287, 0.130526192220052, -0.99144486137381,
    -0.130526192220052, -0.99144486137381, -0.38268343236509, -0.923879532511287,
    -0.608761429008721, -0.793353340291235, -0.793353340291235, -0.608761429008721,
    -0.923879532511287, -0.38268343236509, -0.99144486137381, -0.130526192220052,
    -0.99144486137381, 0.130526192220051, -0.923879532511287, 0.38268343236509,
    -0.793353340291235, 0.608761429008721, -0.608761429008721, 0.793353340291235,
    -0.38268343236509, 0.923879532511287, -0.130526192220052, 0.99144486137381,
) * 5 + (
    0.38268343236509, 0.923879532511287, 0.923879532511287, 0.38268343236509,
    0.923879532511287, -0.38268343236509, 0.38268343236509, -0.923879532511287,
    -0.38268343236509, -0.923879532511287, -0.923879532511287, -0.38268343236509,
    -0.923879532511287, 0.38268343236509, -0.38268343236509, 0.923879532511287,
)


def _i32(v: int) -> int:
    v &= 0xFFFFFFFF
    return v - 0x100000000 if v >= 0x80000000 else v


def _fast_floor(f: float) -> int:
    i = int(f)
    return i if f >= 0.0 else i - 1


def _hash_2d(seed: int, x_primed: int, y_primed: int) -> int:
    h = _i32(seed ^ x_primed ^ y_primed)
    return _i32(h * 0x27D4EB2D)


def _grad_coord_2d(seed: int, x_primed: int, y_primed: int, xd: float, yd: float) -> float:
    h = _hash_2d(seed, x_primed, y_primed)
    h = _i32(h ^ (h >> 15))
    h &= 127 << 1
    return xd * _GRADIENTS_2D[h] + yd * _GRADIENTS_2D[h | 1]


class FastNoiseLite2D:
    """Default OpenSimplex2 2D noise matching Flashback's `new FastNoiseLite()`."""

    def __init__(self, seed: int = 1337, frequency: float = 0.01) -> None:
        self.seed = int(seed)
        self.frequency = float(frequency)

    def get_noise(self, x: float, y: float) -> float:
        x *= self.frequency
        y *= self.frequency

        t = (x + y) * _F2
        x += t
        y += t

        i = _fast_floor(x)
        j = _fast_floor(y)
        xi = x - i
        yi = y - j

        t_unskew = (xi + yi) * _G2
        x0 = xi - t_unskew
        y0 = yi - t_unskew

        ip = _i32(i * _PRIME_X)
        jp = _i32(j * _PRIME_Y)

        a = 0.5 - x0 * x0 - y0 * y0
        if a <= 0.0:
            n0 = 0.0
        else:
            a2 = a * a
            n0 = a2 * a2 * _grad_coord_2d(self.seed, ip, jp, x0, y0)

        c = (2.0 * (1.0 - 2.0 * _G2) * (1.0 / _G2 - 2.0)) * t_unskew + (
            -2.0 * (1.0 - 2.0 * _G2) * (1.0 - 2.0 * _G2) + a
        )
        if c <= 0.0:
            n2 = 0.0
        else:
            x2 = x0 + (2.0 * _G2 - 1.0)
            y2 = y0 + (2.0 * _G2 - 1.0)
            c2 = c * c
            n2 = c2 * c2 * _grad_coord_2d(self.seed, _i32(ip + _PRIME_X), _i32(jp + _PRIME_Y), x2, y2)

        if y0 > x0:
            x1 = x0 + _G2
            y1 = y0 + (_G2 - 1.0)
            b = 0.5 - x1 * x1 - y1 * y1
            if b <= 0.0:
                n1 = 0.0
            else:
                b2 = b * b
                n1 = b2 * b2 * _grad_coord_2d(self.seed, ip, _i32(jp + _PRIME_Y), x1, y1)
        else:
            x1 = x0 + (_G2 - 1.0)
            y1 = y0 + _G2
            b = 0.5 - x1 * x1 - y1 * y1
            if b <= 0.0:
                n1 = 0.0
            else:
                b2 = b * b
                n1 = b2 * b2 * _grad_coord_2d(self.seed, _i32(ip + _PRIME_X), jp, x1, y1)

        return (n0 + n1 + n2) * 99.83685446303647
