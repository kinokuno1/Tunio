import random
import unittest

from tunio_desktop.botcore import Queue, bar, current_line, fmt_time, lyric_pages, parse_time
from tunio_desktop.core import Track


def songs(n):
    return [Track(id=f"s{i}", source="YOUTUBE", title=f"Song {i}", url=f"https://youtu.be/{i}") for i in range(n)]


class QueueTest(unittest.TestCase):
    def test_plays_in_order_then_finishes(self):
        q = Queue()
        q.add(songs(3))
        self.assertEqual(q.advance().id, "s0")
        self.assertEqual(q.advance().id, "s1")
        self.assertEqual(q.advance().id, "s2")
        self.assertIsNone(q.advance())
        self.assertIsNone(q.current)

    def test_loops(self):
        q = Queue()
        q.add(songs(2))
        q.advance()
        q.loop = "track"
        self.assertEqual(q.advance().id, "s0")
        self.assertEqual(q.advance(manual=True).id, "s1")
        q.loop = "queue"
        self.assertEqual(q.advance().id, "s0")

    def test_next_up_remove_move_jump_previous(self):
        q = Queue()
        q.add(songs(4))
        q.advance()
        self.assertEqual(q.add([Track(id="x", source="YOUTUBE", title="X")], next_up=True), 1)
        self.assertEqual([t.id for t in q.upcoming], ["x", "s1", "s2", "s3"])
        self.assertEqual(q.remove(1).id, "x")
        self.assertEqual(q.move(3, 1).id, "s3")
        self.assertEqual([t.id for t in q.upcoming], ["s3", "s1", "s2"])
        self.assertEqual(q.jump(2).id, "s1")
        self.assertEqual(q.previous().id, "s3")
        with self.assertRaises(IndexError):
            q.remove(9)

    def test_shuffle_keeps_current_and_dedupe(self):
        q = Queue()
        q.add(songs(6) + songs(2))
        q.advance()
        q.shuffle(random.Random(1))
        self.assertEqual(q.current.id, "s0")
        self.assertEqual(q.dedupe(), 2)
        self.assertEqual(sorted(t.id for t in q.upcoming), ["s1", "s2", "s3", "s4", "s5"])

    def test_history_is_trimmed(self):
        q = Queue()
        q.add(songs(80))
        for _ in range(70):
            q.advance()
        self.assertEqual(q.current.id, "s69")
        self.assertEqual(len(q.history), Queue.HISTORY)


class TextTest(unittest.TestCase):
    def test_times(self):
        self.assertEqual(fmt_time(83), "1:23")
        self.assertEqual(fmt_time(3723), "1:02:03")
        self.assertEqual(parse_time("1:23"), 83)
        self.assertEqual(parse_time("83"), 83)
        self.assertEqual(parse_time("1m5s"), 65)
        with self.assertRaises(ValueError):
            parse_time("soon")

    def test_bar_pages_and_lines(self):
        self.assertEqual(len(bar(30, 60, 10)), 10)
        self.assertEqual(len(lyric_pages("a\n" * 3000, 100)), 60)
        self.assertEqual(current_line([[0, "a"], [5, "b"], [9, "c"]], 6), 1)


if __name__ == "__main__":
    unittest.main()
