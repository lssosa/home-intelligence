"""Interfaz común de los módulos y registro para poder reemplazarlos sin tocar el resto."""
from __future__ import annotations

from typing import Callable, Dict

_REGISTRY: Dict[str, Dict[str, Callable]] = {}


def register(kind: str, name: str):
    """Registra una implementación: register('detector', 'yolox_m')(factory)."""
    def deco(factory: Callable):
        _REGISTRY.setdefault(kind, {})[name] = factory
        return factory
    return deco


def create(kind: str, name: str, **kwargs):
    try:
        factory = _REGISTRY[kind][name]
    except KeyError as e:
        raise KeyError(f"No hay implementación '{name}' para '{kind}'. Disponibles: {available(kind)}") from e
    return factory(**kwargs)


def available(kind: str) -> list[str]:
    return sorted(_REGISTRY.get(kind, {}).keys())


class ModuleUnavailable(RuntimeError):
    """El módulo no puede correr (falta un modelo o una dependencia). Se documenta y se sigue."""
