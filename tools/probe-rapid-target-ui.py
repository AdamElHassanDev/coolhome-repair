#!/usr/bin/env python3
"""Authorized bounded rapid-target test, only while the AC is confirmed OFF. Restores19°C."""
import subprocess,xml.etree.ElementTree as E,re,time,json

def run(*a):return subprocess.check_output(a,stderr=subprocess.STDOUT).decode()
def dump():
 run('adb','shell','uiautomator','dump','/sdcard/repair-rapid-ui.xml');return E.fromstring(run('adb','shell','cat','/sdcard/repair-rapid-ui.xml'))
def tap(n):
 a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds')));run('adb','shell','input','tap',str((a+c)//2),str((b+d)//2))
def value(r):
 for n in r.iter('node'):
  match=re.fullmatch(r'Target temperature\s*·\s*(\d+(?:[.,]\d+)?)°C',n.get('text',''))
  if match:return float(match[1].replace(',','.'))
 return None
def off(r):
 n=next((n for n in r.iter('node') if n.get('content-desc')=='AC power'),None)
 return n is not None and n.get('checked')=='false' and n.get('enabled')=='true'
def taps(r,sign):
 n=next(n for n in r.iter('node') if n.get('content-desc','').startswith('Confirmed target temperature'))
 a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds')));density=(d-b)/314
 x=int((a+c)/2+sign*65*density);y=int((b+d)/2+91*density)
 for _ in range(3):run('adb','shell','input','tap',str(x),str(y));time.sleep(.08)
def wait(wanted):
 end=time.monotonic()+30
 while time.monotonic()<end:
  r=dump();v=value(r)
  if v is not None and abs(v-wanted)<.01:
   assert off(r),'AC power changed externally during target test';return r
  time.sleep(.3)
 raise RuntimeError('Target confirmation did not arrive in30seconds; inspect and restore before finishing')
run('adb','shell','input','keyevent','224');run('adb','shell','wm','dismiss-keyguard');run('adb','shell','am','start','-n','net.coolhome.companion/.LoginActivity')
name=json.load(open('research/private/devices.json'))['data']['list'][0]['deviceName']
for _ in range(5):
 r=dump()
 if any(n.get('content-desc')=='Device connectivity' for n in r.iter('node')):break
 n=next((n for n in r.iter('node') if n.get('text')==name),None)
 if n is not None:tap(n);break
 time.sleep(.3)
r=wait(19);assert off(r),'No commands: AC must be confirmed OFF'
print('Baseline target19°C, powerOFF confirmed.',flush=True)
taps(r,1);r=wait(20.5);print('PASS three rapid+ taps: confirmed target20.5°C; power remainedOFF.',flush=True)
taps(r,-1);r=wait(19);print('PASS three rapid− taps: original target19°C restored and confirmed; power remainedOFF.',flush=True)
