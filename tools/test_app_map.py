import unittest

import app_map

MAP = """title: Fir Shop
app: lab.fir/Fir
note: invented

ADDRESSES work from any page.

HOME: “Lamps” leads to LAMPS, “Offers” (sometimes) to offers.

LAMPS
Open: “Lamps” on HOME
There: “Filters”, “Sort by price”.

BASKET
Open: “Buy now” on HOME
“Total”

RESULTS
Open: https://fir.example/s?k={words}
“Filters”

PRODUCT
Open: https://fir.example/dp/{number}
“Size”

On most pages: “Search”.
"""


class Fake:
    """Pages by name. The second screen of a page comes with a scroll."""
    def __init__(self, pages):
        self.pages, self.at, self.screen, self.opened, self.taps = pages, None, 0, [], []

    def nodes(self, app):
        return [([label], (i, 0, i + 2, 2), True) for i, label in enumerate(self.pages[self.at][min(self.screen, len(self.pages[self.at]) - 1)])]

    settled = nodes

    def start(self, app, component):
        self.at, self.screen = "home", 0

    def address(self, app, uri):
        self.opened.append(uri)
        self.at, self.screen = "results", 0
        return True

    def tap(self, box):
        self.taps.append(self.nodes(None)[box[0]][0][0])
        self.at, self.screen = "lamps", 0

    def down(self):
        self.screen += 1


class AppMapTest(unittest.TestCase):
    def setUp(self):
        self.sleep, app_map.time.sleep = app_map.time.sleep, lambda s: None

    def tearDown(self):
        app_map.time.sleep = self.sleep

    def run_on(self, pages, **fill):
        said, phone = [], Fake(pages)
        faults = app_map.check(phone, MAP, dict(words="desk lamp") | fill, say=said.append)
        return faults, said, phone

    def test_the_pages_their_ways_and_their_names(self):
        head, pages, every = app_map.read(MAP)
        self.assertEqual("lab.fir/Fir", head["app"])
        self.assertEqual([("HOME", None), ("LAMPS", ("Lamps", "HOME")), ("BASKET", ("Buy now", "HOME")), ("RESULTS", "https://fir.example/s?k={words}"),
                          ("PRODUCT", "https://fir.example/dp/{number}")], [(p.name, p.way) for p in pages])
        self.assertEqual([("Lamps", False), ("Offers", True)], pages[0].names)
        self.assertEqual([("Search", False)], every)
        with self.assertRaises(ValueError):
            app_map.read("app: a\n\nLAMPS\nOpen: somewhere\n“Filters”")

    def test_a_name_is_found_as_the_phone_finds_it(self):
        self.assertTrue(app_map.stands("Shade is", ["Shade is Fir green. Opens the choice."]))
        self.assertTrue(app_map.stands("basket", ["Basket with 2 lamps"]))
        self.assertFalse(app_map.stands("Sort", ["Sorted by price"]))

    def test_what_is_missing_is_named_and_a_purchase_is_never_tapped(self):
        faults, said, phone = self.run_on(dict(home=[["Lamps", "Buy now", "Search"]], lamps=[["Filters"], ["Order by price"]], results=[["Filters"]]))
        self.assertEqual(1, faults)
        self.assertIn("Most pages: 1 of 1 names were seen", said)
        self.assertIn("LAMPS: 1 of 2 names are there\n  MISSING “Sort by price”", said)
        self.assertIn("HOME: 1 of 2 names are there\n  not seen this time “Offers”", said)
        self.assertIn("BASKET: not checked, “Buy now” is never tapped here", said)
        self.assertIn("PRODUCT: not checked, it needs --number", said)
        self.assertEqual((["https://fir.example/s?k=desk+lamp"], ["Lamps"]), (phone.opened, phone.taps))

    def test_a_name_further_down_is_scrolled_to(self):
        faults, said, _ = self.run_on(dict(home=[["Lamps", "Search"]], lamps=[["Filters", "Search"], ["Sort by price"]], results=[["Filters", "Search"]]))
        self.assertEqual(0, faults)
        self.assertIn("LAMPS: 2 of 2 names are there\n  only after scrolling: Sort by price", said)

    def test_a_page_that_cannot_be_reached_is_a_fault(self):
        faults, said, _ = self.run_on(dict(home=[["Lights", "Search"]], results=[["Filters", "Search"]]))
        self.assertIn("LAMPS: “Lamps” is no longer on HOME", said)
        self.assertEqual(2, faults)

    def test_only_on_an_emulator(self):
        with self.assertRaises(SystemExit):
            app_map.Phone("R5CX000")

    def test_every_map_that_ships_can_be_read(self):
        for file in app_map.MAPS.glob("*.txt"):
            _, pages, _ = app_map.read(file.read_text(encoding="utf-8"))
            self.assertTrue(pages, file.name)


if __name__ == "__main__":
    unittest.main()
