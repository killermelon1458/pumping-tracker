import argparse
import json
from pathlib import Path
import tempfile
import unittest

from tools.summarize_sync_qualification import parse_minute, read_export, summarize


def event(operation, result, minute=42, duration=500, **fields):
    return dict(operation=operation, result=result, epochMinute=minute, durationMs=duration, **fields)


class SyncQualificationSummaryTest(unittest.TestCase):
    def test_keeps_relay_custody_and_confirmed_receipts_distinct(self):
        report = dict(events=[
            event("RELAY_SEND", "QUEUED", transport="ARQS"),
            event("PREVIEW_RECEIPT", "SUCCESS", duration=1500, transport="IP"),
            event("PREVIEW_RECEIPT", "DUPLICATE", duration=900, transport="IP"),
            event("ROUTE_FALLBACK", "SUCCESS", transport="ARQS", fromTransport="IP"),
        ])
        output = summarize(report)
        self.assertIn("RELAY_SEND · ARQS · QUEUED · 1", output)
        self.assertIn("PREVIEW_RECEIPT · IP · SUCCESS · 1 · 1 timed · median 1500 ms", output)
        self.assertIn("PREVIEW_RECEIPT · IP · DUPLICATE · 1", output)
        self.assertIn("ROUTE_FALLBACK · IP → ARQS · SUCCESS · 1", output)

    def test_window_is_half_open_and_reports_only_local_timings(self):
        report = dict(events=[
            event("PREVIEW_RECONCILIATION", "SUCCESS", minute=41, duration=9000),
            event("PREVIEW_RECONCILIATION", "SUCCESS", minute=42, duration=200),
            event("PREVIEW_RECONCILIATION", "SUCCESS", minute=43, duration=600),
            event("PREVIEW_RECONCILIATION", "SUCCESS", minute=44, duration=9000),
        ], omittedDetails=12, omittedSinceProcessStart=2)
        output = summarize(report, since=42, until=44)
        self.assertIn("2 retained rows", output)
        self.assertIn("2 timed · median 400 ms (200–600)", output)
        self.assertIn("12 aged or trimmed · 2 dropped", output)
        self.assertNotIn("9000", output)

    def test_does_not_echo_arbitrary_event_fields_or_invalid_times(self):
        report = dict(events=[
            event("PRIVATE_TEXT", "SUCCESS"),
            event("RELAY_POLL", "EMPTY", duration=True, transport="some-private-name", note="personal"),
        ], build="display name")
        output = summarize(report)
        self.assertIn("Build unknown", output)
        self.assertIn("RELAY_POLL · unspecified · EMPTY · 1", output)
        for private in ("PRIVATE_TEXT", "some-private-name", "personal", "median"):
            self.assertNotIn(private, output)

    def test_rejects_another_export_schema(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / "export.json"
            path.write_text(json.dumps(dict(schema=2, events=[])))
            with self.assertRaises(ValueError):
                read_export(path)
            path.write_text(json.dumps(dict(schema=1, events=[])))
            self.assertEqual([], read_export(path)["events"])

    def test_rejects_ambiguous_window(self):
        self.assertEqual(parse_minute("2026-12-02T12:15-06:00"), parse_minute("2026-12-02T18:15Z"))
        for value in ("2026-12-02T18:15", "2026-12-02T18:15:01Z"):
            with self.assertRaises(argparse.ArgumentTypeError):
                parse_minute(value)


if __name__ == "__main__":
    unittest.main()
