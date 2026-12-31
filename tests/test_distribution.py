"""Ensure paused sources stay out of the generated distribution."""
import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]


class DistributionTests(unittest.TestCase):
    def test_active_and_paused_are_disjoint(self):
        def read(name):
            return json.loads((ROOT / name).read_text(encoding="utf-8"))

        active = [row["internalName"] for row in read("addon-metadata.json")]
        paused = read("maintenance.json")["paused"]
        self.assertEqual(len(active), len(set(active)))
        self.assertEqual(len(paused), len(set(paused)))
        self.assertFalse(set(active) & set(paused))
        self.assertEqual(set(active), set(read("release-state.json")["plugins"]))
        self.assertEqual(active, [row["internalName"] for row in read("plugins.json")])
        self.assertEqual(set(active + paused), {p.parent.name for p in ROOT.glob("Arcana*/manifest.json")})
