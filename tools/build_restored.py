#!/usr/bin/env python3
"""Personal APK restoration. Never changes classes, TLS validation or authentication."""
from pathlib import Path
import subprocess,shutil,xml.etree.ElementTree as E,zipfile,re,json
ROOT=Path(__file__).resolve().parent.parent
TOOLS=ROOT/'tools'; SRC=ROOT/'research/apks/V1.2.5'; WORK=ROOT/'research/restored-build'; OUT=ROOT/'deliverables'
APKTOOL=TOOLS/'apktool.jar'; SDK=Path.home()/'Android/Sdk/build-tools/36.0.0'
def run(*cmd): subprocess.run(list(map(str,cmd)),check=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
OUT.mkdir(exist_ok=True)
run('java','-jar',APKTOOL,'d','-f','-s',SRC/'com.philipsch.androidpr.apk','-o',WORK)
public=E.parse(WORK/'res/values/public.xml'); entries={n.get('id'):n for n in public.getroot()}
for split in sorted(SRC.glob('config.*.apk')):
 if 'armeabi' in split.name or 'arm64' in split.name:
  with zipfile.ZipFile(split) as z:
   for name in z.namelist():
    if name.startswith('lib/'):z.extract(name,WORK)
  continue
 temp=ROOT/'research'/('merge-'+split.stem)
 run('java','-jar',APKTOOL,'d','-f','-s',split,'-o',temp)
 sp=temp/'res/values/public.xml'
 if not sp.exists(): continue
 rename={}
 for n in E.parse(sp).getroot():
  old=entries.get(n.get('id'))
  if old is not None: rename[n.get('name')]=old.get('name')
  elif not n.get('name','').startswith('APKTOOL_DUMMY'):
   public.getroot().append(n);entries[n.get('id')]=n
 for f in (temp/'res').rglob('*'):
  if not f.is_file() or f==sp:continue
  rel=f.relative_to(temp/'res'); target=WORK/'res'/rel
  if rel.as_posix()=='values/attrs.xml':continue
  target.parent.mkdir(parents=True,exist_ok=True)
  if f.suffix=='.xml':
   txt=f.read_text()
   for a,b in rename.items():
    if a.startswith('APKTOOL_DUMMY'):txt=txt.replace(a,b)
   if target.exists():
    oldtree=E.parse(target); newtree=E.fromstring(txt)
    keys={(n.tag,n.get('name')) for n in oldtree.getroot()}
    for n in newtree:
     if (n.tag,n.get('name')) not in keys:oldtree.getroot().append(n)
    oldtree.write(target,encoding='utf-8',xml_declaration=True)
   else:target.write_text(txt)
  else:shutil.copy2(f,target)
public.write(WORK/'res/values/public.xml',encoding='utf-8',xml_declaration=True)
p=WORK/'assets/config/enboli_app_config.yml'; text=p.read_text(); marker='appTabBarConfig:'; before,after=text.rsplit(marker,1)
after='\n'.join(line[1:] if line.startswith('#') else line for line in after.split('\n'));p.write_text(before+marker+after)
A='{http://schemas.android.com/apk/res/android}';E.register_namespace('android',A[1:-1]);mf=WORK/'AndroidManifest.xml';tree=E.parse(mf);m=tree.getroot();m.set('package','net.coolhome.restored')
for key in [A+'requiredSplitTypes',A+'splitTypes']:m.attrib.pop(key,None)
for node in m.iter():
 for k,v in list(node.attrib.items()):
  if 'com.philipsch.androidpr' in v:node.set(k,v.replace('com.philipsch.androidpr','net.coolhome.restored'))
app=m.find('application');app.set(A+'label','Coolhome Restored');app.set(A+'extractNativeLibs','true')
for node in list(app):
 if node.tag=='meta-data' and node.get(A+'name','').startswith('com.android.vending.splits'):app.remove(node)
tree.write(mf,encoding='utf-8',xml_declaration=True)
raw=OUT/'restored-unsigned.apk'; aligned=OUT/'restored-aligned.apk';final=OUT/'coolhome-restored.apk'
run('java','-jar',APKTOOL,'b',WORK,'-o',raw)
run(SDK/'zipalign','-f','-p','4',raw,aligned)
keys=TOOLS/'personal-restoration.p12'
if not keys.exists():run('keytool','-genkeypair','-keystore',keys,'-storepass','personal-build','-keypass','personal-build','-alias','restored','-keyalg','RSA','-keysize','3072','-validity','3650','-dname','CN=Personal Coolhome Restoration')
run(SDK/'apksigner','sign','--ks',keys,'--ks-pass','pass:personal-build','--ks-key-alias','restored','--out',final,aligned)
run(SDK/'apksigner','verify',final)
raw.unlink();aligned.unlink();print(final)
