"""Fixed synthetic runtime probe. No user code, resource or host API."""
import hashlib


def digest():
    return hashlib.sha256(bytes((1, 2, 3))).hexdigest()


def digest_hex(value):
    """Fixed bounded data operation, no code or path interpretation."""
    if not isinstance(value, str) or not 2 <= len(value) <= 32768:
        raise ValueError("invalid input")
    if len(value) % 2 or any(c not in "0123456789abcdef" for c in value):
        raise ValueError("invalid encoding")
    return hashlib.sha256(bytes.fromhex(value)).hexdigest()
