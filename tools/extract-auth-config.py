#!/usr/bin/env python3
"""Extract local OEM protocol configuration from a publicly downloaded APK.
Does not access sessions/passwords, change authentication, or print configuration secrets.
"""
import argparse,pathlib,re,zipfile,os
p=argparse.ArgumentParser();p.add_argument('apk',nargs='?',default='research/apks/V1.2.5/com.philipsch.androidpr.apk');p.add_argument('--output',default='app/src/main/assets/quec-auth.properties');args=p.parse_args()
with zipfile.ZipFile(args.apk) as z: text=z.read('assets/config/enboli_app_config.yml').decode()
match=re.search(r'^  europe:\s*\n(.*?)(?=^  \w|^\w|\Z)',text,re.M|re.S)
if not match:raise SystemExit('OEM Europe configuration is unavailable')
fields={}
for key in ('baseUrl','userDomain','userDomainSecret'):
 m=re.search(r'^    '+key+r':\s*([^\r\n]+)',match[1],re.M)
 if not m:raise SystemExit('OEM account configuration is incomplete')
 fields[key]=m[1].strip().strip("'\"")
if fields['baseUrl']!='https://iot-api.elboni.net':raise SystemExit('Unexpected OEM endpoint; review required')
out=pathlib.Path(args.output);out.parent.mkdir(parents=True,exist_ok=True)
fd=os.open(out,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
with os.fdopen(fd,'w') as f:
 f.write('# Local public-APK OEM protocol configuration; no account credentials.\n')
 for k,v in fields.items():f.write(k+'='+v+'\n')
gitignore=pathlib.Path('.gitignore');existing=gitignore.read_text() if gitignore.exists() else ''
entry='/app/src/main/assets/quec-auth.properties'
if entry not in existing:gitignore.write_text(existing+'\n'+entry+'\n')
print('Local OEM configuration prepared; values withheld.')
