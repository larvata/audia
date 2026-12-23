import unittest
from hybrid_alignment import Word, align, combine, unique_triplets


class AlignmentTest(unittest.TestCase):
    def test_matches_and_missing_word(self):
        fast = [Word(100, 'Down'), Word(640, 'street.')]
        self.assertEqual(align(fast, ['down', 'the', 'street'], 900),
                         ([100, None, 640], [(100, 640)]))

    def test_repeated_words(self):
        fast = [Word(i * 200, 'yes') for i in range(5)]
        self.assertEqual(align(fast, ['yes'] * 5, 1200), ([0, 200, 400, 600, 800], []))
        self.assertEqual(unique_triplets(fast), {})

    def test_empty_and_edges(self):
        self.assertEqual(align([], ['Hello'], 500), ([None], [(0, 500)]))
        self.assertEqual(align([Word(400, 'Hi')], [], 500), ([], [(0, 500)]))
        self.assertEqual(align([Word(0, 'Hi')], ['Well', 'Hi'], 500)[1], [(0, 500)])

    def test_merge_nearby_retries(self):
        fast = [Word(i * 500, t) for i, t in enumerate('a b c d e'.split())]
        self.assertEqual(align(fast, 'a x c y e'.split(), 3000)[1], [(0, 2000)])

    def test_selective_substitution_and_compound(self):
        fast = [Word(0, 'a'), Word(200, 'cloud'), Word(600, 'roadmap'), Word(1300, 'but')]
        q = ['a', 'Claude', 'road', 'map', 'but']
        self.assertTrue(align(fast, q, 1700, selective=True)[1])
        fast.insert(2, Word(440, 'and'))
        q.insert(2, 'and')
        self.assertEqual(align(fast, q, 1700, selective=True),
                         ([0, 200, 440, 600, 1000, 1300], []))

    def test_retry_context_stays_outside_the_replacement(self):
        q = ['Today', 'is', 'Friday.']
        self.assertEqual(combine(q, [20, None, 800], [(20, 800)],
                                 [Word(0, 'before'), Word(22, 'Today'), Word(400, 'is'),
                                  Word(800, 'Friday')]),
                         [Word(22, 'Today'), Word(400, 'is'), Word(800, 'Friday.')])

    def test_invalid_offsets(self):
        with self.assertRaises(ValueError):
            align([Word(0, 'hi'), Word(0, 'there')], [], 800)
