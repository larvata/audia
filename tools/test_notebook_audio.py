import hashlib
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock
from notebook_audio import parse_link, lookup, matches

NB = "00000000-0000-4000-8000-000000000001"
ID = "00000000-0000-4000-8000-000000000002"
LINK = "https://notebooklm.google.com/notebook/" + NB
DIGEST = hashlib.sha256(ID.encode()).hexdigest()


class AudioTest(unittest.IsolatedAsyncioTestCase):
    def test_private_link(self):
        self.assertEqual(parse_link(LINK), (NB, None))
        self.assertEqual(parse_link(LINK + "?artifactId=" + ID), (NB, ID))
        self.assertFalse(matches(NB, DIGEST))
        self.assertTrue(matches(ID, DIGEST))
        with self.assertRaises(ValueError):
            parse_link(LINK.replace("google.com", "google.com.example.org"))

    async def test_exact_id_only(self):
        api = AsyncMock()
        client = SimpleNamespace(artifacts=api)
        for rows in ([], [NB], [ID, ID]):
            api.list_audio.return_value = [SimpleNamespace(id=i) for i in rows]
            with self.assertRaises(ValueError):
                await lookup(client, NB, None, DIGEST, 1000, Path("ignored"))
        api.download_audio.assert_not_called()
        api.list_audio.return_value = [SimpleNamespace(id=i) for i in (NB, ID)]
        self.assertIn("Exact match", await lookup(client, NB, None, DIGEST, 1000, None))
        api.download_audio.assert_not_called()

    async def test_duration_and_destination(self):
        import wave
        async def save(notebook, path, artifact_id):
            self.assertEqual((notebook, artifact_id), (NB, ID))
            with wave.open(path, "wb") as f:
                f.setparams((1, 2, 16000, 0, "NONE", ""))
                f.writeframes(bytes(32000))
        api = AsyncMock()
        api.list_audio.return_value = [SimpleNamespace(id=ID)]
        api.download_audio.side_effect = save
        client = SimpleNamespace(artifacts=api)
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "audio"
            with self.assertRaises(ValueError):
                await lookup(client, NB, ID, DIGEST, 5000, out)
            self.assertFalse(out.exists())
            await lookup(client, NB, ID, DIGEST, 1000, out)
            self.assertTrue(out.is_file())
            with self.assertRaises(FileExistsError):
                await lookup(client, NB, ID, DIGEST, 1000, out)
