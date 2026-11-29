"""Stage A probes of exported schema8 and non-secret logical fixtures.

Not a synchronization engine, crypto implementation or Android/radio test.
All SQLite writes are to disposable in-memory databases, never application storage.
"""
import base64
import json
from pathlib import Path
import sqlite3
import unittest

ROOT = Path(__file__).resolve().parents[2]
SCHEMA = ROOT / 'app/schemas/app.pumping.data.PumpDatabase/8.json'
VECTORS = ROOT / 'docs/sync/logical-vectors.json'


class SynchronizationStageAAuditTest(unittest.TestCase):
    def setUp(self):
        self.schema = json.loads(SCHEMA.read_text())['database']
        self.vectors = json.loads(VECTORS.read_text())
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.execute('PRAGMA foreign_keys=ON')
        for entity in self.schema['entities']:
            table = entity['tableName']
            self.db.execute(entity['createSql'].replace('${TABLE_NAME}', table))
            for index in entity.get('indices', []):
                self.db.execute(index['createSql'].replace('${TABLE_NAME}', table))
        self.db.commit()

    def insert(self, table, **fields):
        self.db.execute(
            f'INSERT INTO {table} ({",".join(fields)}) VALUES ({",".join("?" for _ in fields)})',
            tuple(fields.values()),
        )

    def bag(self, identity='synthetic-bag-a', number=1):
        self.insert('bags', id=identity, number=number, stored=1000, initial=177441,
                    location='Fridge', expires=1000000, notes='', sourceSession=None)
        self.insert('movements', id='add-' + identity, bagId=identity, time=1000,
                    kind='ADD', delta=177441, notes='', oldLocation=None, newLocation=None)

    def feeding(self, identity='synthetic-feed'):
        self.insert('feedings', id=identity, start=2000, end=None, total=10000,
                    source='BREAST_MILK', breastMilk=10000, formula=None,
                    formulaProfileId=None, formulaName='', notes='', created=2000,
                    updated=2000, revision=1, breastfeeding=0, breastfeedingVolume=None)

    def test_current_schema_metadata_is_not_a_uniform_causal_clock(self):
        self.assertEqual(8, self.schema['version'])
        self.assertEqual(12, len(self.schema['entities']))
        columns = lambda table: {r[1] for r in self.db.execute(f'PRAGMA table_info({table})')}
        self.assertIn('revision', columns('feedings'))
        self.assertNotIn('revision', columns('sessions'))
        self.assertNotIn('updated', columns('bags'))
        self.assertEqual({'kind', 'id'}, columns('deletions'))
        self.assertFalse(any('journal' in e['tableName'] for e in self.schema['entities']))

    def test_independent_offline_bag_numbers_collide_in_real_schema(self):
        self.bag()
        with self.assertRaises(sqlite3.IntegrityError):
            self.bag('synthetic-bag-b', 1)
        self.assertEqual(1, self.db.execute('SELECT COUNT(*) FROM bags').fetchone()[0])

    def test_distinct_pumps_can_collide_on_case_insensitive_nickname(self):
        fields = dict(type='STATIONARY', customType='', brand='', model='', notes='', archived=0)
        self.insert('pump_profiles', id='synthetic-pump-a', nickname='Stationary', **fields)
        with self.assertRaises(sqlite3.IntegrityError):
            self.insert('pump_profiles', id='synthetic-pump-b', nickname='stationary', **fields)

    def test_two_locally_valid_withdrawals_require_domain_reconciliation(self):
        v = self.vectors['inventory']
        self.assertEqual(int(v['eachLocalBalance']), int(v['initialMicroliters']) - int(v['withdrawalAMicroliters']))
        self.assertEqual(int(v['eachLocalBalance']), int(v['initialMicroliters']) - int(v['withdrawalBMicroliters']))
        self.bag()
        for identity in ['synthetic-withdrawal-a', 'synthetic-withdrawal-b']:
            self.insert('movements', id=identity, bagId='synthetic-bag-a', time=2000,
                        kind='Feeding', delta=-118294, notes='', oldLocation=None, newLocation=None)
        proposed = self.db.execute('SELECT SUM(delta) FROM movements').fetchone()[0]
        # SQLite/FKs do not enforce the aggregate. Production Kotlin ledger validation must not be bypassed.
        self.assertEqual(int(v['combinedProposedBalance']), proposed)
        self.assertLess(proposed, 0)
        self.assertFalse(self.db.execute('PRAGMA foreign_key_check').fetchall())

    def test_feeding_delete_retains_withdrawal_identity_without_refund(self):
        self.bag(); self.feeding()
        self.insert('movements', id='synthetic-removal', bagId='synthetic-bag-a', time=2000,
                    kind='Feeding', delta=-10000, notes='', oldLocation=None, newLocation=None)
        self.insert('feeding_withdrawals', id='synthetic-request', feedingId='synthetic-feed',
                    feedingRecordId='synthetic-feed', feedingStart=2000, bagId='synthetic-bag-a',
                    bagRecordId='synthetic-bag-a', bagNumber=1, amount=10000, time=2000,
                    movementId='synthetic-removal', movementRecordId='synthetic-removal',
                    reversedAt=None, reversalMovementId=None, reversalRecordId=None,
                    created=2000, updated=2000, revision=1)
        self.db.execute("DELETE FROM feedings WHERE id='synthetic-feed'")
        self.assertEqual((None, 'synthetic-feed', 'synthetic-removal'), self.db.execute(
            'SELECT feedingId,feedingRecordId,movementRecordId FROM feeding_withdrawals').fetchone())
        self.assertEqual(167441, self.db.execute('SELECT SUM(delta) FROM movements').fetchone()[0])

    def test_domain_and_journal_can_rollback_in_one_sqlite_transaction(self):
        # Test-only auxiliary table: no production migration or journaling API is introduced.
        self.db.execute('CREATE TABLE stage_a_journal (id TEXT PRIMARY KEY)')
        self.db.commit()
        with self.assertRaises(sqlite3.IntegrityError):
            with self.db:
                self.feeding()
                self.db.execute("INSERT INTO stage_a_journal VALUES ('synthetic-group')")
                self.insert('movements', id='invalid-missing-dependency', bagId='absent',
                            time=2000, kind='Feeding', delta=-1, notes='', oldLocation=None, newLocation=None)
        self.assertEqual(0, self.db.execute('SELECT COUNT(*) FROM feedings').fetchone()[0])
        self.assertEqual(0, self.db.execute('SELECT COUNT(*) FROM stage_a_journal').fetchone()[0])

    def test_gap_vector_does_not_acknowledge_a_missing_sequence(self):
        v = self.vectors['progress']; seen = set(map(int, v['received']))
        contiguous = int(v['startingContiguous'])
        while contiguous + 1 in seen:
            contiguous += 1
        self.assertEqual(int(v['expectedContiguous']), contiguous)
        missing = set(range(contiguous + 1, max(seen) + 1)) - seen
        self.assertEqual(set(map(int, v['expectedMissing'])), missing)

    def test_vectors_preserve_unknown_zero_and_mixed_integer_quantities(self):
        unknown, zero, mixed = self.vectors['feeding_quantities']
        self.assertIsNone(unknown['breastfeedingVolume'])
        self.assertEqual('0', zero['breastfeedingVolume'])
        self.assertNotEqual(unknown['knownIntake'], zero['knownIntake'])
        self.assertEqual(int(mixed['bottleTotal']), int(mixed['breastMilk']) + int(mixed['formula']))
        self.assertTrue(mixed['additionalIntakeUnknown'])
        self.assertEqual(mixed['knownIntake'], mixed['bottleTotal'])

    def test_opaque_legacy_id_is_accepted_as_sqlite_identity(self):
        self.feeding(self.vectors['opaque_ids'][0])
        self.assertEqual(self.vectors['opaque_ids'][0], self.db.execute('SELECT id FROM feedings').fetchone()[0])

    def test_base64_budget_is_not_the_raw_byte_budget(self):
        # Placeholder bytes, not fake ciphertext or a claim about an unselected crypto suite's overhead.
        data = bytes(64 * 1024)
        encoded = base64.urlsafe_b64encode(data).decode('ascii')
        packet = json.dumps({'headers': {}, 'body': encoded, 'data': {}, 'meta': {}}, separators=(',', ':')).encode()
        self.assertGreater(len(packet), len(data))
        self.assertLess(len(packet), 256 * 1024)
        self.assertEqual(data, base64.urlsafe_b64decode(encoded))


if __name__ == '__main__':
    unittest.main()
