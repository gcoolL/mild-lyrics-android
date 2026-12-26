"""The desktop's modules, as the dump tools know them.

Its big files became folders on 2026-12-24. `desk.whole("renderers")` answers for all the files
of one as if they were still the one: a name is found in whichever file has it, and setting it
(`RD.blit = fake`) reaches each file that took it from there. An older desktop, where it is one
file, answers the same."""
from __future__ import annotations

import importlib
import pkgutil
import sys

# A module whose code is in a folder of another name.
ELSEWHERE = {"lyric_sources": "sources", "lyrics_gui": "viewer"}


class Whole:
    def __init__(self, *names: str) -> None:
        self.__dict__["_names"] = names

    def _files(self) -> list:
        return [m for key, m in list(sys.modules.items())
                if m is not None and any(key == n or key.startswith(n + ".") for n in self._names)]

    def _find(self, name: str) -> list:
        """What the files call `name`, the file that made it first."""
        held = [(m, vars(m)[name]) for m in self._files() if name in vars(m)]

        return [v for m, v in sorted(held, key=lambda h: getattr(h[1], "__module__", None) != h[0].__name__)]

    def __getattr__(self, name: str):
        found = self._find(name)

        if not found and not name.startswith("__"):
            for m in self._files():             # it may be in a file nothing has loaded yet
                for sub in pkgutil.iter_modules(getattr(m, "__path__", ())):
                    importlib.import_module(f"{m.__name__}.{sub.name}")

            found = self._find(name)

        if not found:
            raise AttributeError(f"{self._names[0]} has no {name!r}, in any of its files")

        return found[0]

    def __setattr__(self, name: str, value) -> None:
        was = getattr(self, name)

        for m in self._files():
            if name in vars(m) and vars(m)[name] is was:
                setattr(m, name, value)


def whole(name: str) -> Whole:
    """The desktop's module `name`, every file of it."""
    try:
        importlib.import_module(name)
    except ModuleNotFoundError as gone:
        if name != "lyrics_gui" or gone.name != name:
            raise

        for part in ("viewer.prelude", "viewer.start_up", "viewer.window.lyrics_view"):     # what it stood for
            importlib.import_module(part)

    return Whole(name, *([ELSEWHERE[name]] if name in ELSEWHERE else []))
