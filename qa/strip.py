from zipfile import ZipFile
from pathlib import Path
with ZipFile('local/combined.jar','w') as out:
    for line in Path('deps.txt').read_text().splitlines():
        if not line.endswith('.jar'):continue
        jar=Path('local/libs')/line.split('/')[-1]
        with ZipFile(jar) as z:
            for n in z.namelist():
                if n.endswith('.class') and not n.startswith('META-INF/'):out.writestr(n,z.read(n))
