"""Check the vendored notices, generated in-app text, and pinned native dependency."""
from pathlib import Path
import re
import sys
import json

root = Path(__file__).resolve().parents[1]
vendor = root / "third_party/airplay2-sender-cpp"
for path in [root / "LICENSE", vendor / "LICENSE", vendor / "NOTICE", vendor / "licenses/THIRD-PARTY-NOTICES.txt", vendor / "third_party/ed25519/LICENSE.txt"]:
    assert path.is_file() and path.stat().st_size > 200, path
asset = (root / "app/src/main/assets/licenses.txt").read_text(encoding="utf-8")
for path in [root / "LICENSE", vendor / "NOTICE", vendor / "licenses/THIRD-PARTY-NOTICES.txt"]:
    assert path.read_text(encoding="utf-8") in asset, path
alac = vendor / "third_party/apple-alac"
assert (alac / "LICENSE").read_text(encoding="utf-8") in asset
assert "c38887c5c5e64a4b31108733bd79ca9b2496d987" in (alac / "UPSTREAM.txt").read_text()
assert "Copyright (c) 2011 Apple Inc." in asset
assert re.search(r"GIT_TAG\s+[a-f0-9]{40}", (vendor / "CMakeLists.txt").read_text())
assert re.search(r"[a-f0-9]{40}", (vendor / "UPSTREAM.txt").read_text())
assert "compileOnly 'io.github.libxposed:api:102.0.0'" in (root / "app/build.gradle").read_text()
catalog = json.loads((root / "licenses/runtime-components.json").read_text())
listed = {entry['coordinate'] for entry in catalog}
dependencies = Path(sys.argv[1]) if len(sys.argv) == 2 else root / "app/build/runtime-dependencies.txt"
resolved = set(dependencies.read_text().splitlines())
assert len(listed) == len(catalog)
assert set(re.findall(r"implementation '([^']+)'", (root / "app/build.gradle").read_text())) <= listed
assert listed == resolved, "Update the reviewed runtime license catalog when dependencies change"
reviewed = {'MIT', 'Apache-2.0', 'LGPL-3.0-or-later AND Apache-2.0', 'Apache-2.0 WITH LLVM-exception'}
assert all(entry['license'] in reviewed and entry.get('licensePom') for entry in catalog)
for name in ['DEXKIT-2.3.1.txt', 'XPOSED-RUNTIME-KIT-0.2.2.txt', 'FLATBUFFERS-23.5.26.txt', 'LIBCXX-1.2.0.txt']:
    assert (root / 'licenses' / name).read_text() in asset
assert all(coordinate in asset for coordinate in listed)
print("Native dependencies are pinned; licenses and in-app notices match")
