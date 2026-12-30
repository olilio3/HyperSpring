#!/usr/bin/env python3
"""Textos de la app para traducir al chino (app/src/main/assets/i18n/zh.json).

  python3 local-build/i18n_texts.py actualizar   añade los textos nuevos, conserva lo traducido
  python3 local-build/i18n_texts.py comprobar    dice qué falta y qué está mal (sale con 1 si hay errores)

El archivo es un diccionario «texto en inglés»: «texto en chino». Los textos se sacan del código:
I18n.t / I18n.f (el segundo argumento), las tablas s() e i() de I18n y los perfiles de Presets.
Al cambiar un texto en inglés cambia su llave: su traducción vieja se quita y hay que repetirla.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java/com/icehome/up"
OUT = ROOT / "app/src/main/assets/i18n/zh.json"
TOKEN = re.compile(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])+\'|//[^\n]*|/\*.*?\*/|\s+|\w+|.', re.S)
MARK = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]")


def clean(src):
    """Los trozos del código, sin espacios ni comentarios."""
    return [t for t in TOKEN.findall(src) if not t.isspace() and not t.startswith(("//", "/*"))]


def text(tokens):
    """El texto de una o varias cadenas unidas con «+»; None si hay algo que no sea texto fijo."""
    if not tokens or any(t[0] != '"' and t != "+" for t in tokens):
        return None
    return "".join(json.loads(t.replace("\\'", "'")) for t in tokens if t != "+")


def args(tokens, start):
    """Los argumentos de una llamada (o los elementos de una lista) que empieza en start."""
    depth, out = 1, [[]]
    for t in tokens[start:]:
        if t in ("(", "[", "{"):
            depth += 1
        elif t in (")", "]", "}"):
            depth -= 1
            if depth == 0:
                break
        if t == "," and depth == 1:
            out.append([])
        else:
            out[-1].append(t)
    return out


def collect():
    found, bad = [], []

    def add(tokens, where):
        s = text(tokens)
        if s is None:
            bad.append(f"{where}: no es un texto fijo: {' '.join(tokens)[:100]}")
        elif s and s not in found:
            found.append(s)

    for path in sorted(SRC.rglob("*.java")):
        tk = clean(path.read_text(encoding="utf-8"))
        for i in range(len(tk) - 3):
            if tk[i] == "I18n" and tk[i + 1] == "." and tk[i + 2] in ("t", "f") and tk[i + 3] == "(":
                a = args(tk, i + 4)
                if path.name == "Presets.java" and a[1][0] == "(":
                    continue                    # el nombre y la descripción de un perfil: abajo
                add(a[1], path.name)
            elif path.name == "I18n.java" and tk[i] in ("s", "i") and tk[i + 1] == "(" and tk[i + 2][0] == '"':
                for one in args(tk, i + 2)[1:]:
                    if one != ["null"]:
                        add(one, path.name)
            elif path.name == "Presets.java" and tk[i] == "{" and tk[i + 1][0] == '"':
                a = args(tk, i + 1)
                if len(a) >= 5 and a[4][:1] == ["new"]:
                    add(a[1], path.name)
                    add(a[3], path.name)
    return found, bad


def main():
    order = sys.argv[1] if len(sys.argv) > 1 else ""
    if order not in ("actualizar", "comprobar"):
        sys.exit(__doc__)
    found, bad = collect()
    old = json.loads(OUT.read_text(encoding="utf-8")) if OUT.exists() else {}
    if order == "actualizar":
        for k, v in old.items():
            if v and k not in found:
                print("se quita (el texto en inglés ya no existe):", repr(k), "->", repr(v))
        old = {k: old.get(k, "") for k in found}
        OUT.parent.mkdir(parents=True, exist_ok=True)
        OUT.write_text(json.dumps(old, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    missing = [k for k in found if k not in old]
    if missing:
        bad.append(f"faltan {len(missing)} textos en zh.json: usa «actualizar»")
    for k, v in old.items():
        # Los %s y %d tienen que ser los mismos; con números (%2$s) se pueden cambiar de orden.
        plain = lambda s: sorted(re.sub(r"\d+\$", "", m) for m in MARK.findall(s))
        if v and "%" in k and plain(k) != plain(v):
            bad.append(f"los % no coinciden: {k!r} -> {v!r}")
    print(f"{len(found)} textos, {sum(1 for v in old.values() if v)} traducidos")
    for b in bad:
        print("ERROR", b)
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
