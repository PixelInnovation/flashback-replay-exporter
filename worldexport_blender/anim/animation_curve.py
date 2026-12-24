from enum import IntEnum
import math
import struct
from typing import BinaryIO, Callable, Sequence, TypeAlias

from .. import binary_io, common
from .curve_types import CurveLike


class CurveFormat(IntEnum):
    NO_DATA = 0
    POS = 1
    POS_ROT = 2
    POS_ROT_SCALE = 3

    def num_channels(self) -> int:
        if self == CurveFormat.NO_DATA:
            return 0
        if self == CurveFormat.POS:
            return 3
        if self == CurveFormat.POS_ROT:
            return 7
        if self == CurveFormat.POS_ROT_SCALE:
            return 10
        raise TypeError("Not a valid curve format index: " + str(self))


VectorOperator: TypeAlias = Callable[[float, float, float], tuple[float, float, float]]
QuaternionOperator: TypeAlias = Callable[[float, float, float, float], tuple[float, float, float, float]]
TickToFrame: TypeAlias = Callable[[float], float]
"""Maps a replay tick onto a scene frame. See `ReplayImportContext.tick_to_frame`."""


class AnimationCurve(CurveLike):
    format: CurveFormat = CurveFormat.POS_ROT_SCALE
    tick_offset: int = 0
    length: int = 0

    @property
    def end_tick(self) -> int:
        return self.tick_offset + self.length

    pos_x: list[float]
    pos_y: list[float]
    pos_z: list[float]

    rot_w: list[float]
    rot_x: list[float]
    rot_y: list[float]
    rot_z: list[float]

    scale_x: list[float]
    scale_y: list[float]
    scale_z: list[float]

    def __init__(self) -> None:
        self.pos_x = []
        self.pos_y = []
        self.pos_z = []

        self.rot_w = []
        self.rot_x = []
        self.rot_y = []
        self.rot_z = []

        self.scale_x = []
        self.scale_y = []
        self.scale_z = []

    def has_position(self) -> bool:
        return self.format in (CurveFormat.POS, CurveFormat.POS_ROT, CurveFormat.POS_ROT_SCALE)

    def has_rotation(self) -> bool:
        return self.format in (CurveFormat.POS_ROT, CurveFormat.POS_ROT_SCALE)

    def has_scale(self) -> bool:
        return self.format == CurveFormat.POS_ROT_SCALE

    def read(self, f: BinaryIO):
        self.format = CurveFormat(struct.unpack('>b', f.read(1))[0])
        self.tick_offset = binary_io.read_int(f)
        length: int = binary_io.read_int(f)
        self.length = length

        def read_channel(curve: list[float]):
            data = f.read(length * 4)
            floats = struct.unpack(f'>{length}f', data)
            curve.extend(floats)

        if self.has_position():
            read_channel(self.pos_x)
            read_channel(self.pos_y)
            read_channel(self.pos_z)

        if self.has_rotation():
            read_channel(self.rot_w)
            read_channel(self.rot_x)
            read_channel(self.rot_y)
            read_channel(self.rot_z)

        if self.has_scale():
            read_channel(self.scale_x)
            read_channel(self.scale_y)
            read_channel(self.scale_z)

    def to_key_arrays(
        self,
        base_datapath: str,
        tick_to_frame: TickToFrame,
        pos_transform: VectorOperator | None = None,
        rot_transform: QuaternionOperator | None = None,
        scale_transform: VectorOperator | None = None,
    ) -> dict[tuple[str, int], list[tuple[float, float]]]:
        """Convert to per-channel `(frame, value)` lists with quaternion hemisphere continuity."""
        if self.length <= 0 or self.format == CurveFormat.NO_DATA:
            return {}

        if base_datapath and not base_datapath.endswith('.'):
            base_datapath += '.'

        frames = [tick_to_frame(tick + self.tick_offset) for tick in range(self.length)]
        return self._pack_channels(
            base_datapath,
            frames,
            self.pos_x, self.pos_y, self.pos_z,
            self.rot_w, self.rot_x, self.rot_y, self.rot_z,
            self.scale_x, self.scale_y, self.scale_z,
            pos_transform, rot_transform, scale_transform,
        )

    def to_warped_key_arrays(
        self,
        base_datapath: str,
        frame_tick_pairs: Sequence[tuple[float, float]],
        pos_transform: VectorOperator | None = None,
        rot_transform: QuaternionOperator | None = None,
        scale_transform: VectorOperator | None = None,
    ) -> dict[tuple[str, int], list[tuple[float, float]]]:
        """Resample this curve onto arbitrary `(frame, fractional_replay_tick)` pairs
        using linear interpolation for position/scale and shortest-path SLERP for rotation.

        Used when Flashback speed ramps, timelapses, or freeze frames make tick->frame non-linear.
        """
        if self.length <= 0 or self.format == CurveFormat.NO_DATA:
            return {}

        if base_datapath and not base_datapath.endswith('.'):
            base_datapath += '.'

        start = float(self.tick_offset)
        end_incl = float(self.tick_offset + self.length - 1)

        out_frames: list[float] = []
        px: list[float] = []
        py: list[float] = []
        pz: list[float] = []
        rw: list[float] = []
        rx: list[float] = []
        ry: list[float] = []
        rz: list[float] = []
        sx: list[float] = []
        sy: list[float] = []
        sz: list[float] = []

        for frame, rtick in frame_tick_pairs:
            if rtick < start - 1e-4 or rtick > end_incl + 1.0 - 1e-4:
                continue

            local_t = max(0.0, min(float(self.length - 1), rtick - start))
            i0 = int(math.floor(local_t))
            i1 = min(self.length - 1, i0 + 1)
            alpha = local_t - i0

            out_frames.append(frame)

            if self.has_position():
                px.append(self.pos_x[i0] + (self.pos_x[i1] - self.pos_x[i0]) * alpha)
                py.append(self.pos_y[i0] + (self.pos_y[i1] - self.pos_y[i0]) * alpha)
                pz.append(self.pos_z[i0] + (self.pos_z[i1] - self.pos_z[i0]) * alpha)

            if self.has_rotation():
                if i0 == i1 or alpha <= 1e-6:
                    w, x, y, z = self.rot_w[i0], self.rot_x[i0], self.rot_y[i0], self.rot_z[i0]
                else:
                    w, x, y, z = common.slerp_quat_tuple(
                        (self.rot_w[i0], self.rot_x[i0], self.rot_y[i0], self.rot_z[i0]),
                        (self.rot_w[i1], self.rot_x[i1], self.rot_y[i1], self.rot_z[i1]),
                        alpha,
                    )
                rw.append(w)
                rx.append(x)
                ry.append(y)
                rz.append(z)

            if self.has_scale():
                sx.append(self.scale_x[i0] + (self.scale_x[i1] - self.scale_x[i0]) * alpha)
                sy.append(self.scale_y[i0] + (self.scale_y[i1] - self.scale_y[i0]) * alpha)
                sz.append(self.scale_z[i0] + (self.scale_z[i1] - self.scale_z[i0]) * alpha)

        if not out_frames:
            return {}

        return self._pack_channels(
            base_datapath,
            out_frames,
            px, py, pz,
            rw, rx, ry, rz,
            sx, sy, sz,
            pos_transform, rot_transform, scale_transform,
        )

    def _pack_channels(
        self,
        base_datapath: str,
        frames: list[float],
        pos_x: list[float], pos_y: list[float], pos_z: list[float],
        rot_w: list[float], rot_x: list[float], rot_y: list[float], rot_z: list[float],
        scale_x: list[float], scale_y: list[float], scale_z: list[float],
        pos_transform: VectorOperator | None,
        rot_transform: QuaternionOperator | None,
        scale_transform: VectorOperator | None,
    ) -> dict[tuple[str, int], list[tuple[float, float]]]:
        arrays: dict[tuple[str, int], list[tuple[float, float]]] = {}

        if self.has_position():
            pos_path = base_datapath + 'location'
            xp, yp, zp = _apply_vector_operator(pos_x, pos_y, pos_z, pos_transform)
            arrays[(pos_path, 0)] = list(zip(frames, xp))
            arrays[(pos_path, 1)] = list(zip(frames, yp))
            arrays[(pos_path, 2)] = list(zip(frames, zp))

        if self.has_rotation():
            rot_path = base_datapath + 'rotation_quaternion'
            wp, xp, yp, zp = _apply_quat_operator(rot_w, rot_x, rot_y, rot_z, rot_transform)
            quats = common.enforce_quat_continuity(list(zip(wp, xp, yp, zp)))
            arrays[(rot_path, 0)] = [(f, q[0]) for f, q in zip(frames, quats)]
            arrays[(rot_path, 1)] = [(f, q[1]) for f, q in zip(frames, quats)]
            arrays[(rot_path, 2)] = [(f, q[2]) for f, q in zip(frames, quats)]
            arrays[(rot_path, 3)] = [(f, q[3]) for f, q in zip(frames, quats)]

        if self.has_scale():
            scale_path = base_datapath + 'scale'
            xp, yp, zp = _apply_vector_operator(scale_x, scale_y, scale_z, scale_transform)
            arrays[(scale_path, 0)] = list(zip(frames, xp))
            arrays[(scale_path, 1)] = list(zip(frames, yp))
            arrays[(scale_path, 2)] = list(zip(frames, zp))

        return arrays


def _apply_vector_operator(
    x: list[float], y: list[float], z: list[float], operator: VectorOperator | None
) -> tuple[list[float], list[float], list[float]]:
    if operator is None:
        return (x, y, z)
    n = len(x)
    xp = [0.0] * n
    yp = [0.0] * n
    zp = [0.0] * n
    for i in range(n):
        xp[i], yp[i], zp[i] = operator(x[i], y[i], z[i])
    return (xp, yp, zp)


def _apply_quat_operator(
    w: list[float], x: list[float], y: list[float], z: list[float], operator: QuaternionOperator | None
) -> tuple[list[float], list[float], list[float], list[float]]:
    if operator is None:
        return (w, x, y, z)
    n = len(w)
    dw = [0.0] * n
    dx = [0.0] * n
    dy = [0.0] * n
    dz = [0.0] * n
    for i in range(n):
        dw[i], dx[i], dy[i], dz[i] = operator(w[i], x[i], y[i], z[i])
    return (dw, dx, dy, dz)
