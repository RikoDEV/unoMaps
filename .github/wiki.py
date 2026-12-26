"""The GitHub wiki, from docs/wiki.

    python .github/wiki.py check                      every link in the documentation leads somewhere
    python .github/wiki.py build <folder> <repo URL>  the pages as the wiki takes them

In the repository a page links to another as `Page.md` and to a file as `../../path`, so that both work when read there.
The wiki wants `Page` and the file's full address.
"""

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
PAGES = ROOT / "docs" / "wiki"
LINK = re.compile(r"\]\(([^)\s]+)\)")
# Code, in a block or in a line: what looks like a link there is not one.
CODE = re.compile(r"^```.*?^```|`[^`\n]*`", re.MULTILINE | re.DOTALL)


def anchors(page: pathlib.Path) -> set[str]:
    """The anchors GitHub makes of a page's headings."""
    text = re.sub(r"^```.*?^```", "", page.read_text(encoding="utf-8"), flags=re.MULTILINE | re.DOTALL)
    headings = re.findall(r"^#{1,6} +(.+?) *$", text, re.MULTILINE)
    return {re.sub(r"[^\w\- ]", "", h.lower()).replace(" ", "-") for h in headings}


def documents() -> list[pathlib.Path]:
    top = [ROOT / n for n in ("README.md", "README.pl.md", "CONTRIBUTING.md", "SECURITY.md", "app/README.md", "server/README.md")]
    return top + sorted((ROOT / "docs").rglob("*.md"))


def check() -> int:
    broken = []
    for page in documents():
        for link in LINK.findall(CODE.sub("", page.read_text(encoding="utf-8"))):
            if re.match(r"[a-z]+:", link):
                continue
            path, _, anchor = link.partition("#")
            target = (page.parent / path).resolve() if path else page
            if not target.exists() or (anchor and target.suffix == ".md" and anchor not in anchors(target)):
                broken.append(f"{page.relative_to(ROOT)}: {link}")
    print("\n".join(broken) or "every link leads somewhere")
    return 1 if broken else 0


def build(out: pathlib.Path, repository: str) -> int:
    def wiki_link(match: re.Match) -> str:
        link = match[1]
        if link.startswith("../../"):
            return f"]({repository}/blob/main/{link[6:]})"
        path, mark, anchor = link.partition("#")
        if path.endswith(".md") and (PAGES / path).is_file():
            return f"]({path[:-3]}{mark}{anchor})"
        return match[0]

    # The repository is the source: a page taken out of it is taken out of the wiki.
    for old in out.glob("*.md"):
        old.unlink()
    for page in PAGES.glob("*.md"):
        (out / page.name).write_text(LINK.sub(wiki_link, page.read_text(encoding="utf-8")), encoding="utf-8", newline="\n")
    return 0


if __name__ == "__main__":
    match sys.argv[1:]:
        case ["check"]:
            sys.exit(check())
        case ["build", folder, repository]:
            sys.exit(build(pathlib.Path(folder), repository.rstrip("/")))
        case _:
            sys.exit(__doc__)
