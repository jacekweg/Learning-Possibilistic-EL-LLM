import csv
import hashlib
import io
import json
import os
import tempfile
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Iterator


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def read_jsonl(path: str | Path) -> Iterator[dict[str, Any]]:
    source = Path(path)
    with source.open("r", encoding="utf-8") as handle:
        for line_number, line in enumerate(handle, 1):
            if not line.strip():
                continue
            try:
                value = json.loads(line)
            except json.JSONDecodeError as error:
                raise ValueError(f"Invalid JSON on line {line_number} of {source}") from error
            if not isinstance(value, dict):
                raise ValueError(f"Expected a JSON object on line {line_number} of {source}")
            yield value


@contextmanager
def atomic_output(path: Path, *, overwrite: bool = True):
    """Write to a temporary file so readers only see the finished result"""
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=path.parent) as directory:
        staged = Path(directory) / path.name
        with staged.open("w", encoding="utf-8", newline="") as stream:
            yield stream
            if not overwrite:
                stream.flush()
                os.fsync(stream.fileno())

        if overwrite:
            staged.replace(path)
        else:
            # the link fails safely if another job wrote the file first
            os.link(staged, path)


def read_csv(path: Path) -> list[dict]:
    with path.open(newline="", encoding="utf-8") as stream:
        return list(csv.DictReader(stream))


def csv_text(records: list[dict]) -> str:
    stream = io.StringIO(newline="")
    writer = csv.DictWriter(stream, fieldnames=list(records[0]), lineterminator="\n")
    writer.writeheader()
    writer.writerows(records)
    return stream.getvalue()


def write_csv(path: Path, rows: list[dict]) -> None:
    with atomic_output(path) as stream:
        stream.write(csv_text(rows))


def atomic_write_json(path: str | Path, value: Any) -> None:
    with atomic_output(Path(path)) as stream:
        json.dump(value, stream, indent=2, ensure_ascii=False, sort_keys=True)
        stream.write("\n")


def sha256_file(path: str | Path) -> str:
    digest = hashlib.sha256()
    with Path(path).open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()
