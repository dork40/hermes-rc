"""Repo-root entry point so `hermes plugins install dork40/hermes-rc` works.
The real plugin lives in plugin/hermes-rc/."""
import importlib.util
import sys
from pathlib import Path

_impl = Path(__file__).resolve().parent / "plugin" / "hermes-rc" / "__init__.py"
_spec = importlib.util.spec_from_file_location("hermes_rc_impl", _impl)
_mod = importlib.util.module_from_spec(_spec)
sys.modules["hermes_rc_impl"] = _mod
_spec.loader.exec_module(_mod)

register = _mod.register
