"""Pure-Python parser for Flashback `.zip` archives and `editor_states/<uuid>.json`.

Parses `metadata.json`, auto-discovers the companion `editor_states/<uuid>.json`,
and streams Flashback's binary `c*.flashback` chunks to extract all version-independent
Flashback-native actions (tick boundaries, entity trajectories, local player profile &
60Hz accurate positions, and optional Simple Voice Chat audio).
"""

from dataclasses import dataclass, field
import json
import os
import struct
from typing import Any
import wave
import zipfile

FLASHBACK_MAGIC = 0xD780E884


@dataclass
class EntityPoseSample:
    tick: int
    x: float
    y: float
    z: float
    yaw: float
    pitch: float
    head_y_rot: float
    on_ground: bool


@dataclass
class LocalPlayerInfo:
    uuid: str
    name: str
    initial_pos: tuple[float, float, float]
    initial_rot: tuple[float, float, float]  # yaw, pitch, head_y_rot


@dataclass
class VoiceChatClip:
    tick: int
    source_uuid: str
    pcm_samples: list[int]
    clip_type: int  # 0=static, 1=locational, 2=entity
    position: tuple[float, float, float] | None = None
    distance: float = 0.0


@dataclass
class FlashbackRecording:
    uuid: str
    name: str
    version_string: str | None
    world_name: str | None
    total_ticks: int
    markers: dict[int, dict[str, Any]] = field(default_factory=dict)
    chunks: dict[str, dict[str, Any]] = field(default_factory=dict)
    local_players: list[LocalPlayerInfo] = field(default_factory=list)
    # dimension -> entity_id -> list[EntityPoseSample]
    entity_tracks: dict[str, dict[int, list[EntityPoseSample]]] = field(default_factory=dict)
    # entity_id -> tick -> list[(x, y, z, yaw, pitch)]
    accurate_positions: dict[int, dict[int, list[tuple[float, float, float, float, float]]]] = field(default_factory=dict)
    voice_clips: list[VoiceChatClip] = field(default_factory=list)


class _Buf:
    __slots__ = ('data', 'pos', 'end')

    def __init__(self, data: bytes | memoryview, start: int = 0, end: int | None = None) -> None:
        self.data = memoryview(data)
        self.pos = start
        self.end = len(self.data) if end is None else end

    def remaining(self) -> int:
        return self.end - self.pos

    def read_bytes(self, n: int) -> bytes:
        if self.pos + n > self.end:
            raise EOFError(f"Unexpected EOF reading {n} bytes")
        out = bytes(self.data[self.pos:self.pos + n])
        self.pos += n
        return out

    def skip(self, n: int) -> None:
        self.pos = min(self.end, self.pos + n)

    def read_u8(self) -> int:
        b = self.data[self.pos]
        self.pos += 1
        return b

    def read_i8(self) -> int:
        val = struct.unpack_from('>b', self.data, self.pos)[0]
        self.pos += 1
        return val

    def read_bool(self) -> bool:
        return self.read_u8() != 0

    def read_i16(self) -> int:
        val = struct.unpack_from('>h', self.data, self.pos)[0]
        self.pos += 2
        return val

    def read_i32(self) -> int:
        val = struct.unpack_from('>i', self.data, self.pos)[0]
        self.pos += 4
        return val

    def read_u32(self) -> int:
        val = struct.unpack_from('>I', self.data, self.pos)[0]
        self.pos += 4
        return val

    def read_i64(self) -> int:
        val = struct.unpack_from('>q', self.data, self.pos)[0]
        self.pos += 8
        return val

    def read_f32(self) -> float:
        val = struct.unpack_from('>f', self.data, self.pos)[0]
        self.pos += 4
        return val

    def read_f64(self) -> float:
        val = struct.unpack_from('>d', self.data, self.pos)[0]
        self.pos += 8
        return val

    def read_varint(self) -> int:
        result = 0
        shift = 0
        for _ in range(5):
            b = self.read_u8()
            result |= (b & 0x7F) << shift
            if (b & 0x80) == 0:
                if result >= 0x80000000:
                    result -= 0x100000000
                return result
            shift += 7
        raise ValueError("VarInt exceeds 5 bytes")

    def read_string(self) -> str:
        length = self.read_varint()
        if length < 0:
            raise ValueError(f"Negative string length: {length}")
        return self.read_bytes(length).decode('utf-8', errors='replace')

    def read_uuid(self) -> str:
        hi = self.read_bytes(8)
        lo = self.read_bytes(8)
        raw = hi + lo
        h = raw.hex()
        return f"{h[0:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:32]}"


def load_editor_state_json(filepath: str) -> dict[str, Any]:
    with open(filepath, 'r', encoding='utf-8') as f:
        return json.load(f)


def find_editor_state_for_zip(zip_path: str, replay_uuid: str) -> str | None:
    """Auto-locate Flashback's companion `<gameDir>/flashback/editor_states/<uuid>.json`."""
    filename = f"{replay_uuid}.json"
    zip_dir = os.path.dirname(os.path.abspath(zip_path))
    parent_dir = os.path.dirname(zip_dir)

    candidates = [
        os.path.join(parent_dir, 'editor_states', filename),
        os.path.join(zip_dir, 'editor_states', filename),
        os.path.join(zip_dir, filename),
        os.path.expanduser(os.path.join('~', 'Library', 'Application Support', 'minecraft', 'flashback', 'editor_states', filename)),
        os.path.expanduser(os.path.join('~', '.minecraft', 'flashback', 'editor_states', filename)),
    ]
    appdata = os.environ.get('APPDATA')
    if appdata:
        candidates.append(os.path.join(appdata, '.minecraft', 'flashback', 'editor_states', filename))

    for cand in candidates:
        if os.path.isfile(cand):
            return cand
    return None


def read_flashback_zip(
    zip_path: str,
    parse_entities: bool = True,
    parse_voice_chat: bool = False,
) -> FlashbackRecording:
    """Read `metadata.json` and optionally stream `c*.flashback` chunks from a Flashback `.zip`."""
    with zipfile.ZipFile(zip_path, 'r') as zf:
        meta = json.loads(zf.read('metadata.json').decode('utf-8'))

        markers: dict[int, dict[str, Any]] = {}
        raw_markers = meta.get('markers') or {}
        for k, v in raw_markers.items():
            try:
                markers[int(k)] = v
            except ValueError:
                pass

        chunks = meta.get('chunks') or {}
        total_ticks = int(meta.get('total_ticks') or sum(int(c.get('duration', 0)) for c in chunks.values()))

        rec = FlashbackRecording(
            uuid=str(meta.get('uuid', '')),
            name=str(meta.get('name', 'Unnamed')),
            version_string=meta.get('version_string'),
            world_name=meta.get('world_name'),
            total_ticks=total_ticks,
            markers=markers,
            chunks=chunks,
        )

        if not parse_entities and not parse_voice_chat:
            return rec

        chunk_tick_offset = 0
        for chunk_name, chunk_meta in chunks.items():
            if chunk_name not in zf.namelist():
                chunk_tick_offset += int(chunk_meta.get('duration', 0))
                continue
            raw_chunk = zf.read(chunk_name)
            try:
                _parse_chunk_stream(
                    raw_chunk,
                    chunk_tick_offset,
                    rec,
                    parse_entities=parse_entities,
                    parse_voice_chat=parse_voice_chat,
                )
            except Exception as e:
                print(f"Warning: stopped parsing Flashback chunk '{chunk_name}' early: {e}")
            chunk_tick_offset += int(chunk_meta.get('duration', 0))

        return rec


def _parse_chunk_stream(
    raw: bytes,
    start_tick: int,
    rec: FlashbackRecording,
    parse_entities: bool,
    parse_voice_chat: bool,
) -> None:
    buf = _Buf(raw)
    magic = buf.read_u32()
    if magic != FLASHBACK_MAGIC:
        raise ValueError(f"Invalid Flashback chunk magic: 0x{magic:08X}")

    action_count = buf.read_varint()
    action_names: dict[int, str] = {}
    for i in range(action_count):
        action_names[i] = buf.read_string()

    snapshot_size = buf.read_i32()
    if snapshot_size < 0:
        raise ValueError(f"Invalid snapshot size: {snapshot_size}")

    snapshot_end = buf.pos + snapshot_size
    if parse_entities and snapshot_size > 0:
        _consume_actions(_Buf(raw, buf.pos, snapshot_end), action_names, start_tick, rec, parse_entities, False)

    buf.pos = snapshot_end
    _consume_actions(buf, action_names, start_tick, rec, parse_entities, parse_voice_chat)


def _consume_actions(
    buf: _Buf,
    action_names: dict[int, str],
    tick: int,
    rec: FlashbackRecording,
    parse_entities: bool,
    parse_voice_chat: bool,
) -> int:
    while buf.remaining() > 0:
        action_id = buf.read_varint()
        payload_size = buf.read_i32()
        if payload_size < 0 or payload_size > buf.remaining():
            break

        payload_start = buf.pos
        payload_end = payload_start + payload_size
        name = action_names.get(action_id, '')

        if name == 'flashback:action/next_tick':
            tick += 1
        elif parse_entities and name == 'flashback:action/move_entities':
            _decode_move_entities(_Buf(buf.data, payload_start, payload_end), tick, rec)
        elif parse_entities and name == 'flashback:action/create_local_player':
            _decode_create_local_player(_Buf(buf.data, payload_start, payload_end), rec)
        elif parse_entities and name == 'flashback:action/accurate_player_position_optional':
            _decode_accurate_player_pos(_Buf(buf.data, payload_start, payload_end), tick, rec)
        elif parse_voice_chat and name == 'flashback:action/simple_voice_chat_sound_optional':
            _decode_voice_chat(_Buf(buf.data, payload_start, payload_end), tick, rec)

        buf.pos = payload_end

    return tick


def _decode_move_entities(p: _Buf, tick: int, rec: FlashbackRecording) -> None:
    try:
        level_count = p.read_varint()
        for _ in range(level_count):
            dim_key = p.read_string()
            dim_map = rec.entity_tracks.setdefault(dim_key, {})
            entity_count = p.read_varint()
            for _ in range(entity_count):
                entity_id = p.read_varint()
                x = p.read_f64()
                y = p.read_f64()
                z = p.read_f64()
                yaw = p.read_f32()
                pitch = p.read_f32()
                head_y_rot = p.read_f32()
                on_ground = p.read_bool()
                dim_map.setdefault(entity_id, []).append(
                    EntityPoseSample(tick, x, y, z, yaw, pitch, head_y_rot, on_ground)
                )
    except Exception:
        pass


def _decode_create_local_player(p: _Buf, rec: FlashbackRecording) -> None:
    try:
        uuid = p.read_uuid()
        x = p.read_f64()
        y = p.read_f64()
        z = p.read_f64()
        x_rot = p.read_f32()  # pitch
        y_rot = p.read_f32()  # yaw
        y_head_rot = p.read_f32()
        _vx = p.read_f64()
        _vy = p.read_f64()
        _vz = p.read_f64()
        # GameProfile starts with UUID (16 bytes) + name (VarInt string)
        _profile_uuid = p.read_uuid()
        name = p.read_string()
        if not any(lp.uuid == uuid for lp in rec.local_players):
            rec.local_players.append(LocalPlayerInfo(uuid, name, (x, y, z), (y_rot, x_rot, y_head_rot)))
    except Exception:
        pass


def _decode_accurate_player_pos(p: _Buf, tick: int, rec: FlashbackRecording) -> None:
    try:
        entity_id = p.read_varint()
        count = p.read_varint()
        samples: list[tuple[float, float, float, float, float]] = []
        for _ in range(count):
            x = p.read_f64()
            y = p.read_f64()
            z = p.read_f64()
            yaw = p.read_f32()
            pitch = p.read_f32()
            samples.append((x, y, z, yaw, pitch))
        if samples:
            rec.accurate_positions.setdefault(entity_id, {})[tick] = samples
    except Exception:
        pass


def _decode_voice_chat(p: _Buf, tick: int, rec: FlashbackRecording) -> None:
    try:
        source_uuid = p.read_uuid()
        sample_count = p.read_varint()
        pcm = [p.read_i16() for _ in range(sample_count)]
        clip_type = p.read_i8()
        pos = None
        distance = 0.0
        if clip_type == 1:
            pos = (p.read_f64(), p.read_f64(), p.read_f64())
            distance = p.read_f32()
        elif clip_type == 2:
            _whispering = p.read_bool()
            distance = p.read_f32()
        rec.voice_clips.append(VoiceChatClip(tick, source_uuid, pcm, clip_type, pos, distance))
    except Exception:
        pass


def export_voice_clips_wav(clips: list[VoiceChatClip], output_wav: str, sample_rate: int = 48000) -> bool:
    """Mix decoded Simple Voice Chat PCM clips onto a timeline WAV file."""
    if not clips:
        return False
    samples_per_tick = sample_rate // 20
    max_len = 0
    for c in clips:
        end_sample = c.tick * samples_per_tick + len(c.pcm_samples)
        if end_sample > max_len:
            max_len = end_sample
    if max_len <= 0:
        return False

    mix = [0] * max_len
    for c in clips:
        offset = c.tick * samples_per_tick
        for i, s in enumerate(c.pcm_samples):
            idx = offset + i
            if 0 <= idx < max_len:
                mix[idx] += s

    clamped = [max(-32768, min(32767, v)) for v in mix]
    os.makedirs(os.path.dirname(os.path.abspath(output_wav)), exist_ok=True)
    with wave.open(output_wav, 'wb') as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        wf.writeframes(struct.pack(f'<{len(clamped)}h', *clamped))
    return True
