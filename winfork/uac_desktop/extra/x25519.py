"""Minimal pure-Python X25519 (RFC 7748) for WireGuard/WARP key pairs.

Only used to generate fresh key pairs and derive the public key from a
private key; performance is irrelevant at this size.
"""
from __future__ import annotations

import base64
import os

_P = 2 ** 255 - 19
_A24 = 121665


def _decode_u(b: bytes) -> int:
    return int.from_bytes(b, "little") & ((1 << 255) - 1)


def _decode_scalar(k: bytes) -> int:
    b = bytearray(k)
    b[0] &= 248
    b[31] &= 127
    b[31] |= 64
    return int.from_bytes(b, "little")


def _encode_u(x: int) -> bytes:
    return (x % _P).to_bytes(32, "little")


def x25519(scalar: bytes, u: bytes = (9).to_bytes(32, "little")) -> bytes:
    k = _decode_scalar(scalar)
    x1 = _decode_u(u)
    x2, z2 = 1, 0
    x3, z3 = x1, 1
    swap = 0
    for t in range(254, -1, -1):
        kt = (k >> t) & 1
        swap ^= kt
        if swap:
            x2, x3 = x3, x2
            z2, z3 = z3, z2
        swap = kt
        a = (x2 + z2) % _P
        aa = a * a % _P
        b = (x2 - z2) % _P
        bb = b * b % _P
        e = (aa - bb) % _P
        c = (x3 + z3) % _P
        d = (x3 - z3) % _P
        da = d * a % _P
        cb = c * b % _P
        x3 = (da + cb) ** 2 % _P
        z3 = x1 * (da - cb) ** 2 % _P
        x2 = aa * bb % _P
        z2 = e * (aa + _A24 * e) % _P
    if swap:
        x2, x3 = x3, x2
        z2, z3 = z3, z2
    return _encode_u(x2 * pow(z2, _P - 2, _P) % _P)


def generate_private_key_b64() -> str:
    return base64.b64encode(os.urandom(32)).decode("ascii")


def public_key_b64(private_b64: str) -> str:
    raw = base64.b64decode(private_b64)
    return base64.b64encode(x25519(raw)).decode("ascii")
