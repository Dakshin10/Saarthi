"""Host-side device drivers (MockDeviceDriver for CI & UiAutomator2Driver for adb devices)."""
from __future__ import annotations

import hashlib
import importlib
from dataclasses import dataclass, field
from typing import Any, Protocol


@dataclass
class UiElement:
    resource_id: str | None = None
    text: str | None = None
    content_desc: str | None = None
    class_name: str | None = None
    region: str | None = None
    clickable: bool = True
    checked: bool | None = None
    bounds: tuple[int, int, int, int] = (0, 0, 100, 100)


@dataclass
class ScreenDump:
    package: str
    elements: list[UiElement] = field(default_factory=list)
    signature: str = ""

    def compute_signature(self) -> str:
        if self.signature:
            return self.signature
        parts = [
            f"{el.resource_id or ''}:{el.text or el.content_desc or ''}"
            for el in self.elements
        ]
        raw = f"{self.package}|" + "|".join(parts)
        return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:16]


@dataclass
class DeviceInfo:
    oem_family: str
    os_skin: str
    os_build: str
    ui_locale: str
    app_version_code: int | None = None


class DeviceDriver(Protocol):
    def get_device_info(self, package: str | None = None) -> DeviceInfo: ...
    def launch_package(self, package: str) -> bool: ...
    def launch_intent(self, action: str, extras: dict[str, str] | None = None) -> bool: ...
    def dump_hierarchy(self) -> ScreenDump: ...
    def tap_element(self, element: UiElement) -> bool: ...
    def hold_element(self, element: UiElement) -> bool: ...
    def scroll_down(self) -> bool: ...
    def swipe(self, direction: str = "down") -> bool: ...
    def input_text(self, text: str) -> bool: ...
    def press_home(self) -> bool: ...


class MockDeviceDriver:
    """Deterministic screen-sequence driver for host-side CI and unit tests."""

    def __init__(
        self,
        screens: list[ScreenDump],
        *,
        device_info: DeviceInfo | None = None,
    ) -> None:
        self._screens = screens or [ScreenDump(package="com.android.settings", elements=[])]
        self._idx = 0
        self._info = device_info or DeviceInfo(
            oem_family="samsung",
            os_skin="one_ui",
            os_build="MOCK_BUILD_1",
            ui_locale="en-IN",
            app_version_code=100,
        )
        self.actions_log: list[str] = []

    def get_device_info(self, package: str | None = None) -> DeviceInfo:
        return self._info

    def launch_package(self, package: str) -> bool:
        self.actions_log.append(f"launch_package:{package}")
        return True

    def launch_intent(self, action: str, extras: dict[str, str] | None = None) -> bool:
        self.actions_log.append(f"launch_intent:{action}")
        return True

    def dump_hierarchy(self) -> ScreenDump:
        return self._screens[min(self._idx, len(self._screens) - 1)]

    def _advance(self) -> None:
        if self._idx + 1 < len(self._screens):
            self._idx += 1

    def tap_element(self, element: UiElement) -> bool:
        sel = element.resource_id or element.text or element.content_desc
        self.actions_log.append(f"tap:{sel}")
        self._advance()
        return True

    def hold_element(self, element: UiElement) -> bool:
        sel = element.resource_id or element.text or element.content_desc
        self.actions_log.append(f"hold:{sel}")
        self._advance()
        return True

    def scroll_down(self) -> bool:
        self.actions_log.append("scroll_down")
        self._advance()
        return True

    def swipe(self, direction: str = "down") -> bool:
        self.actions_log.append(f"swipe:{direction}")
        self._advance()
        return True

    def input_text(self, text: str) -> bool:
        self.actions_log.append(f"input_text:{text}")
        self._advance()
        return True

    def press_home(self) -> bool:
        self.actions_log.append("press_home")
        self._idx = 0
        return True


class UiAutomator2Driver:
    """Real adb / uiautomator2 driver (runs strictly on host desktop/CI, never on phone app)."""

    def __init__(self, serial: str | None = None) -> None:
        try:
            u2 = importlib.import_module("uiautomator2")
        except ImportError as exc:
            raise RuntimeError(
                "uiautomator2 package is required on host for live adb replay. "
                "Install with: pip install uiautomator2"
            ) from exc
        self._d: Any = u2.connect(serial) if serial else u2.connect()

    def get_device_info(self, package: str | None = None) -> DeviceInfo:
        info = self._d.device_info
        brand = str(info.get("brand", "")).lower()
        oem = (
            "samsung"
            if "samsung" in brand
            else "xiaomi"
            if any(x in brand for x in ("xiaomi", "redmi", "poco"))
            else "oppo_realme"
            if any(x in brand for x in ("oppo", "realme", "oneplus"))
            else "vivo"
            if any(x in brand for x in ("vivo", "iqoo"))
            else "pixel"
        )
        ver_code: int | None = None
        if package:
            app_info = self._d.app_info(package)
            if isinstance(app_info, dict) and app_info.get("versionCode") is not None:
                ver_code = int(app_info["versionCode"])
        return DeviceInfo(
            oem_family=oem,
            os_skin="stock",
            os_build=str(self._d.shell("getprop ro.build.display.id").output).strip(),
            ui_locale=str(self._d.shell("getprop persist.sys.locale").output).strip() or "en",
            app_version_code=ver_code,
        )

    def launch_package(self, package: str) -> bool:
        self._d.app_start(package)
        return True

    def launch_intent(self, action: str, extras: dict[str, str] | None = None) -> bool:
        cmd = ["am", "start", "-a", action]
        for k, v in (extras or {}).items():
            cmd.extend(["--es", k, v])
        self._d.shell(" ".join(cmd))
        return True

    def dump_hierarchy(self) -> ScreenDump:
        import xml.etree.ElementTree as ET

        xml_str = str(self._d.dump_hierarchy())
        root = ET.fromstring(xml_str)
        pkg = ""
        els: list[UiElement] = []
        for node in root.iter("node"):
            if not pkg and node.attrib.get("package"):
                pkg = node.attrib["package"]
            els.append(
                UiElement(
                    resource_id=node.attrib.get("resource-id") or None,
                    text=node.attrib.get("text") or None,
                    content_desc=node.attrib.get("content-desc") or None,
                    class_name=node.attrib.get("class") or None,
                    clickable=node.attrib.get("clickable") == "true",
                )
            )
        return ScreenDump(package=pkg or "unknown", elements=els)

    def tap_element(self, element: UiElement) -> bool:
        if element.resource_id:
            self._d(resourceId=element.resource_id).click()
            return True
        if element.text:
            self._d(text=element.text).click()
            return True
        if element.content_desc:
            self._d(description=element.content_desc).click()
            return True
        return False

    def hold_element(self, element: UiElement) -> bool:
        if element.resource_id:
            self._d(resourceId=element.resource_id).long_click()
            return True
        if element.text:
            self._d(text=element.text).long_click()
            return True
        return False

    def scroll_down(self) -> bool:
        self._d.swipe_ext("up", scale=0.6)
        return True

    def swipe(self, direction: str = "down") -> bool:
        self._d.swipe_ext(direction, scale=0.6)
        return True

    def input_text(self, text: str) -> bool:
        self._d.send_keys(text)
        return True

    def press_home(self) -> bool:
        self._d.press("home")
        return True
