"""Write the version of images in the prod overlay (CYBER-629), for the GitOps pull request of the CI.

Only the `newTag` line of each named image changes: comments, blank lines and the rest of the file stay as they
are. The registry address is never written here: Argo CD adds it (infra/terraform/gitops/applications.tf).

    python .github/scripts/set_image_tags.py <kustomization.yaml> <40-character commit> <image> [<image>...]
    python .github/scripts/set_image_tags.py <kustomization.yaml> --list    # the images of the overlay
"""
import re
import sys
from pathlib import Path

TAG = re.compile(r"^[0-9a-f]{40}$")
NAME = re.compile(r"^(\s*)- name: tiko/([a-z0-9-]+)\s*$")
NEW_TAG = re.compile(r"^(\s*)newTag:\s*\S+\s*$")


def images(text):
    """Names of the images of the `images:` list, without the tiko/ prefix."""
    return [m.group(2) for line in text.splitlines() if (m := NAME.match(line))]


def set_tags(text, tag, names):
    if not TAG.match(tag):
        raise ValueError(f"the tag must be a full commit id (40 hexadecimal characters), not {tag!r}")
    unknown = sorted(set(names) - set(images(text)))
    if unknown:
        raise ValueError(f"not in the overlay: {', '.join(unknown)}")
    lines = text.splitlines(keepends=True)
    current = None
    for i, line in enumerate(lines):
        if m := NAME.match(line):
            current = m.group(2)
        elif current and (m := NEW_TAG.match(line)):
            if current in names:
                end = "\r\n" if line.endswith("\r\n") else "\n" if line.endswith("\n") else ""
                lines[i] = f"{m.group(1)}newTag: {tag}{end}"
            current = None
    return "".join(lines)


def main(argv):
    if len(argv) == 2 and argv[1] == "--list":
        print(" ".join(images(Path(argv[0]).read_text(encoding="utf-8"))))
        return 0
    if len(argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    path, tag, names = Path(argv[0]), argv[1], argv[2:]
    with path.open(encoding="utf-8", newline="") as f:
        text = f.read()
    try:
        updated = set_tags(text, tag, names)
    except ValueError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    with path.open("w", encoding="utf-8", newline="") as f:
        f.write(updated)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
