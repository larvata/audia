"""Compare a private Notebook link with a playback ID digest. No network by default."""
import argparse
import asyncio
import hashlib
import re
import subprocess
import tempfile
from pathlib import Path
from urllib.parse import parse_qs, urlsplit
from uuid import UUID


def parse_link(link):
    url = urlsplit(link.strip())
    parts = url.path.strip("/").split("/")
    if (url.scheme != "https" or url.netloc not in {"notebooklm.google.com", "notebook.google.com"}
            or len(parts) != 2 or parts[0] != "notebook"):
        raise ValueError("Expected a Google Notebook URL")
    ids = parse_qs(url.query, keep_blank_values=True).get("artifactId", [])
    if len(ids) > 1:
        raise ValueError("Ambiguous artifact ID")
    return str(UUID(parts[1])), str(UUID(ids[0])) if ids else None


def matches(value, digest):
    return hashlib.sha256(value.encode()).hexdigest() == digest


async def lookup(client, notebook, artifact, digest, duration, output):
    if artifact and not matches(artifact, digest):
        raise ValueError("Selected artifact differs from Android media ID")
    items = await client.artifacts.list_audio(notebook)
    candidates = [a.id for a in items if matches(a.id, digest)]
    if len(candidates) != 1:
        raise ValueError("No unique audio ID match")
    if output is None:
        return "Exact match in the notebook audio list."
    with tempfile.TemporaryDirectory(dir=output.parent) as work:
        path = Path(work) / "audio.m4a"
        await client.artifacts.download_audio(notebook, str(path), artifact_id=candidates[0])
        seconds = subprocess.check_output([
            "ffprobe", "-v", "error", "-protocol_whitelist", "file", "-select_streams", "a:0",
            "-show_entries", "stream=duration", "-of", "csv=p=0", str(path)
        ], text=True, stderr=subprocess.DEVNULL)
        if abs(round(float(seconds) * 1000) - duration) > 1000:
            raise ValueError("Duration mismatch")
        output.hardlink_to(path)
    return "Exact audio ID and duration verified. Audio saved."


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--online", action="store_true", help="Use an existing notebooklm-py profile")
    parser.add_argument("--output", type=Path, help="Save matching audio only, requires --online")
    args = parser.parse_args()
    if args.output and (not args.online or args.output.exists()):
        parser.error("Saving requires --online and a new destination")
    result = re.search(r'idHash=([a-f0-9]{64}) duration=([0-9]+)', args.probe.read_text())
    if not result:
        parser.error("No media ID digest and duration found")
    digest, duration = result.groups()
    notebook, artifact = parse_link(input("Notebook or Audio Overview link: "))
    print("Notebook ID matches:", matches(notebook, digest))
    print("Audio ID matches:", matches(artifact, digest) if artifact else "missing from link")
    if args.online:
        from notebooklm import NotebookLMClient
        async with NotebookLMClient.from_storage() as client:
            print(await lookup(client, notebook, artifact, digest, int(duration), args.output))


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except Exception as exc:
        # Never print private share links or signed download URLs.
        raise SystemExit(f"Could not verify audio ({type(exc).__name__}).") from None
