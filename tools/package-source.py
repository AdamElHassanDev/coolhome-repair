#!/usr/bin/env python3
"""Package maintainable source and reports, excluding accounts, local OEM config and signing keys."""
from pathlib import Path
import zipfile,hashlib,json
root=Path(__file__).resolve().parent.parent
out=root/'deliverables';out.mkdir(exist_ok=True)
with zipfile.ZipFile(out/'coolhome-source.zip','w',zipfile.ZIP_DEFLATED) as archive:
 for name in ['README.md','settings.gradle','build.gradle','app/build.gradle','gradle.properties','gradlew','gradlew.bat','.gitignore']:
  p=root/name
  if p.exists():archive.write(p,p.relative_to(root))
 for folder in ['app/src','core/src','docs','gradle/wrapper','tools','output/pdf']:
  for p in (root/folder).rglob('*'):
   if not p.is_file() or p.name=='quec-auth.properties':continue
   if folder=='tools' and p.suffix not in ['.sh','.py','.java']:continue
   if 'jadx' in p.relative_to(root).parts:continue
   archive.write(p,p.relative_to(root))
with zipfile.ZipFile(out/'coolhome-source.zip') as archive:
 names=archive.namelist()
 assert 'app/build.gradle' in names and 'app/src/main/AndroidManifest.xml' in names
 assert not any('research/' in n or n.endswith(('.p12','.jks','.keystore')) or 'quec-auth.properties' in n for n in names)
rows={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in out.iterdir() if p.is_file() and p.name!='SHA256SUMS.json'}
(out/'SHA256SUMS.json').write_text(json.dumps(rows,indent=2)+'\n')
print('Source archive packaged; private account snapshots, local OEM config and signing keys excluded.')
