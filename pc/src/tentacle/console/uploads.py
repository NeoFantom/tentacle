"""Attachments sent from the console: validated when received, written only when
the message is actually typed in (recalled messages never touch the disk)."""
from __future__ import annotations

import base64
import binascii
import datetime
import os
import re
import secrets

IMAGE_MAGIC = ((b"\x89PNG\r\n\x1a\n", "png"), (b"\xff\xd8\xff", "jpg"), (b"GIF87a", "gif"), (b"GIF89a", "gif"))
MAX_IMAGE_BYTES = 20 * 1024 * 1024
MAX_FILE_BYTES = 25 * 1024 * 1024
MAX_COUNT = 10
UNSAFE_NAME = re.compile(r'[\x00-\x1f\x7f/\\:*?"<>|]')


def image_ext(data: bytes) -> str | None:
    for magic, ext in IMAGE_MAGIC:
        if data.startswith(magic):
            return ext
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "webp"
    return None


def _b64(item, what: str, i: int) -> bytes:
    try:
        return base64.b64decode(str((item or {}).get("data") or ""), validate=True)
    except (ValueError, binascii.Error, AttributeError):
        raise ValueError(f"{what} {i} is damaged.") from None


def decode_images(images) -> list[tuple[bytes, str]]:
    blobs = []
    for i, im in enumerate(list(images or [])[:MAX_COUNT], 1):
        data = _b64(im, "Image", i)
        ext = image_ext(data)
        if not ext:
            raise ValueError(f"Image {i} is not a PNG, JPEG, GIF or WebP image.")
        if len(data) > MAX_IMAGE_BYTES:
            raise ValueError(f"Image {i} is too large.")
        blobs.append((data, ext))
    return blobs


def safe_name(raw, i: int) -> str:
    name = UNSAFE_NAME.sub("_", os.path.basename(str(raw or "").replace("\\", "/"))).strip().lstrip(".-").strip()
    if not name:
        return f"file{i}"
    if len(name) > 100:
        stem, dot, ext = name.rpartition(".")
        name = (stem[:100 - len(ext) - 1] + "." + ext) if dot and 0 < len(ext) <= 12 else name[:100]
    return name


def decode_files(files) -> list[tuple[bytes, str]]:
    out = []
    for i, f in enumerate(list(files or [])[:MAX_COUNT], 1):
        data = _b64(f, "File", i)
        if len(data) > MAX_FILE_BYTES:
            raise ValueError(f"File {i} is too large (at most {MAX_FILE_BYTES // 1024 // 1024} MB).")
        out.append((data, safe_name(f.get("name"), i)))
    return out


def write(upload_dir: str, blobs, files, now=None) -> tuple[list[str], list[str]]:
    """Write attachments under <upload_dir>/<date>/; return (image paths, file paths)."""
    if not blobs and not files:
        return [], []
    now = now or datetime.datetime.now()
    d = os.path.join(upload_dir, now.strftime("%Y-%m-%d"))
    os.makedirs(d, mode=0o700, exist_ok=True)
    stem = now.strftime("%H%M%S") + "-" + secrets.token_hex(2)
    imgs, docs = [], []
    for i, (data, ext) in enumerate(blobs, 1):
        p = os.path.join(d, f"{stem}-{i}.{ext}")
        _write_new(p, data)
        imgs.append(p)
    for i, (data, name) in enumerate(files, 1):
        p = os.path.join(d, f"{stem}-f{i}-{name}")
        _write_new(p, data)
        docs.append(p)
    return imgs, docs


def _write_new(path: str, data: bytes) -> None:
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(data)


def message_with_paths(text: str, images: list[str], files: list[str]) -> str:
    if images:
        text = (text + "\n\n" if text else "") + "(Images attached from the console; view them with Read)\n" + "\n".join(images)
    if files:
        text = (text + "\n\n" if text else "") + "(Files attached from the console, saved on this computer)\n" + "\n".join(files)
    return text
