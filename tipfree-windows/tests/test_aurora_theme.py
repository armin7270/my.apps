"""3.2.13: aurora light/dark theme from Armin's approved preview."""
import os
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from tipfree_windows import theme
from tipfree_windows.version import VERSION, VERSION_CODE


def test_version():
    assert (VERSION, VERSION_CODE) == ("3.2.13", 38)


def test_aurora_tokens_both_themes():
    light, dark = theme.tokens("light"), theme.tokens("dark")
    assert dark["bg"] == "#03060F" and dark["accent"] == "#2EE6A8"
    assert dark["surface"] == "rgba(16,30,56,0.72)"
    assert light["text"] == "#0B1E3A" and light["accent"] == "#047857"
    for name in ("light", "dark"):
        qss = theme.stylesheet(name, "fa")
        assert "Vazirmatn" in qss and "border-radius: 20px" in qss
