"""Fabrique app/src/main/resources/lieux.txt depuis le répertoire officiel des rues (© swisstopo).

    curl -O https://data.geo.admin.ch/ch.swisstopo.amtliches-strassenverzeichnis/amtliches-strassenverzeichnis_ch/amtliches-strassenverzeichnis_ch_2056.csv.zip
    python3 tools/lieux/generer.py amtliches-strassenverzeichnis_ch_2056.csv.zip
    REGENERER_LIEUX=1 ./gradlew testDebugUnitTest --tests '*PlacesFileTest'   # ajoute la sonorité de chaque nom
"""
import csv
import io
import pathlib
import re
import sys
import zipfile

# Genève d'abord : à égalité de son, c'est le nom le plus proche de chez lui.
CANTONS = ["GE", "VD", "VS", "FR", "NE", "JU"]
SORTIE = pathlib.Path(__file__).parents[2] / "app/src/main/resources/lieux.txt"


def lisible(nom):
    nom = re.sub(r"[^\W\d_]{3,}", lambda m: m[0].capitalize() if m[0].isupper() else m[0], nom)
    nom = re.sub(r"(?<=[-'])(De|DE|Du|DU|Des|La|LA|Le|LE|Les)(?=[- ])", lambda m: m[0].lower(), nom)
    return re.sub(r"\s+", " ", nom).strip()


noms = {canton: set() for canton in CANTONS}
with zipfile.ZipFile(sys.argv[1]) as archive:
    fichier = next(n for n in archive.namelist() if n.endswith(".csv"))
    for ligne in csv.DictReader(io.TextIOWrapper(archive.open(fichier), "utf-8-sig"), delimiter=";"):
        if ligne["COM_CANTON"] not in noms:
            continue
        rue, commune = ligne["STN_LABEL"], re.sub(r" \(\w\w\)$", "", ligne["COM_NAME"])
        localites = [re.sub(r"^\d+\s+", "", x.strip()) for x in ligne["ZIP_LABEL"].split(",")]
        if len(rue) > 3 and not rue.startswith("A dénommer") and not re.match(r"^[A-Z]?\d", rue):
            noms[ligne["COM_CANTON"]].add(lisible(rue))
        noms[ligne["COM_CANTON"]].update(re.sub(r" (\d+|[A-Z]{2})$", "", x) for x in [commune, *localites] if len(x) > 2)

deja, lignes = set(), []
for canton in CANTONS:
    lignes.append(f"#{canton}")
    lignes += sorted(noms[canton] - deja)
    deja |= noms[canton]
SORTIE.write_text("\n".join(lignes) + "\n", encoding="utf-8")
print(len(deja), "noms,", SORTIE.stat().st_size, "octets")
